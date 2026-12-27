package de.xclipsen.testmod

import de.xclipsen.ircbridge.divan.DivanTools
import de.xclipsen.ircbridge.divan.DivanTreasure
import de.xclipsen.ircbridge.divan.ScavengedTool
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntitySpawnReason
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import java.util.Locale
import java.util.UUID
import kotlin.math.hypot
import kotlin.random.Random

/**
 * The Metal Detector game of the Mines of Divan in the `travel_crystal_hollows` world, for a run of the Divan Treasure Macro
 * (scenario `divan` of [AutoTest]): the `TREASURE` readings, a chest beside the treasure's spot, the find line, one Scavenged
 * tool every [FINDS_PER_TOOL] finds and the four Keepers. It proves how the macro's steps play together, not how Hypixel plays:
 * how often readings come, where the chest shows up and what a Keeper answers is assumed. Server thread.
 */
object SimDivan {
	/** The base point of the cached lobby's Mines (docs/testing.md). */
	private val BASE = BlockPos(749, 104, 406)
	/** Where the Keepers stand, by the offsets of Skyblocker's solver: about 20 blocks above the treasure spots. */
	private val KEEPERS = mapOf(
		ScavengedTool.DIAMOND_AXE to BlockPos(711, 88, 398), ScavengedTool.LAPIS_SWORD to BlockPos(777, 88, 404),
		ScavengedTool.EMERALD_HAMMER to BlockPos(747, 88, 368), ScavengedTool.GOLD_HAMMER to BlockPos(741, 88, 434),
	)
	private const val FINDS_PER_TOOL = 3
	private const val READING_INTERVAL = 10
	private const val CHEST_DISTANCE = 4.0
	private const val CHEST_DELAY = 10
	/** The furthest spot lies 66 blocks from the base point. */
	private const val MINES_RADIUS = 80.0

	private val spots = DivanTreasure.spots(BASE)
	private var random = Random(1)
	private var running = false
	private var treasure = -1
	private var nearTicks = 0
	private var chest: BlockPos? = null
	private var replaced: BlockState? = null
	private var finds = 0
	private var lastFind = 0
	private val keepers = HashMap<UUID, ScavengedTool>()

	fun reset() {
		running = false
		chest = null
		keepers.clear()
		finds = 0
	}

	/** Gives the Metal Detector, puts up the Keepers and hides the first treasure. */
	fun start(server: MinecraftServer, player: ServerPlayer, seed: Long) {
		random = Random(seed)
		running = true
		lastFind = server.tickCount
		player.inventory.setItem(DETECTOR_SLOT, SkyblockItems.metalDetector())
		KEEPERS.forEach { (tool, at) -> putKeeper(player.level(), tool, at) }
		hide()
	}

	fun tick(server: MinecraftServer) {
		if (!running) return
		val player = server.playerList.players.firstOrNull() ?: return
		if (hypot(player.x - BASE.x, player.z - BASE.z) > MINES_RADIUS) return
		val spot = spots[treasure]
		val distance = DivanTreasure.readingAt(spot, player.x, player.y, player.z)
		if (server.tickCount % READING_INTERVAL == 0 && SkyblockItems.skyblockId(player.mainHandItem) == DivanTools.METAL_DETECTOR_ID) {
			player.sendSystemMessage(Component.literal(String.format(Locale.ROOT, "§3§lTREASURE: §b%.1fm", distance)), true)
		}
		nearTicks = if (distance < CHEST_DISTANCE) nearTicks + 1 else 0
		if (chest == null && nearTicks >= CHEST_DELAY) putChest(player)
	}

	/** A right click on a block: true when it opened the treasure. */
	fun onUseBlock(player: ServerPlayer, pos: BlockPos): Boolean {
		if (!running || pos != chest) return false
		val level = player.level()
		level.setBlockAndUpdate(pos, replaced ?: Blocks.AIR.defaultBlockState())
		chest = null
		finds++
		val tool = if (finds % FINDS_PER_TOOL == 0) ScavengedTool.entries.getOrNull(finds / FINDS_PER_TOOL - 1) else null
		tool?.let { player.inventory.add(SkyblockItems.scavengedTool(it.itemId, it.keeper)) }
		player.sendSystemMessage(Component.literal("§aYou found §r${tool?.let { "§9Scavenged ${it.keeper} Tool" } ?: "§aFlawed Jade Gemstone §8x4"} §r§awith your Metal Detector!"))
		val now = level.server.tickCount
		TestWorld.LOGGER.info("[SimDivan] FIND {} at spot {} after {} ticks{}", finds, treasure, now - lastFind, tool?.let { ", with the tool for ${it.keeperName}" } ?: "")
		lastFind = now
		hide()
		return true
	}

	/** A right click on a Keeper takes its tool. */
	fun onUseEntity(player: ServerPlayer, entity: Entity): Boolean {
		val tool = keepers[entity.uuid] ?: return false
		val inventory = player.inventory
		val slot = (0 until inventory.containerSize).firstOrNull { SkyblockItems.skyblockId(inventory.getItem(it)) == tool.itemId }
		if (slot != null) inventory.removeItem(slot, 1)
		TestWorld.LOGGER.info("[SimDivan] {} clicked from {} blocks, {}", tool.keeperName, String.format(Locale.ROOT, "%.1f", player.distanceTo(entity)), if (slot != null) "took its tool" else "nothing to take")
		return true
	}

	private fun hide() {
		var next = random.nextInt(spots.size)
		while (next == treasure) next = random.nextInt(spots.size)
		treasure = next
		nearTicks = 0
	}

	/** Beside the spot on the same floor and not where the player stands; on it when there is no such place. */
	private fun putChest(player: ServerPlayer) {
		val level = player.level()
		val above = BlockPos.of(DivanTreasure.standCell(spots[treasure]))
		val beside = Direction.Plane.HORIZONTAL.map { above.relative(it) }.filter {
			level.getBlockState(it).isAir && level.getBlockState(it.below()).isFaceSturdy(level, it.below(), Direction.UP) && !player.boundingBox.intersects(AABB(it))
		}
		val at = beside.randomOrNull(random) ?: above
		replaced = level.getBlockState(at)
		level.setBlockAndUpdate(at, Blocks.CHEST.defaultBlockState())
		chest = at
		TestWorld.LOGGER.info("[SimDivan] chest at {}, spot {}, player at {}", at.toShortString(), treasure, player.position())
	}

	/** A villager under its name stand on the floor nearest [at], as Hypixel builds its NPCs. */
	private fun putKeeper(level: ServerLevel, tool: ScavengedTool, at: BlockPos) {
		val floor = BlockPos.betweenClosedStream(at.offset(-KEEPER_SEARCH, -KEEPER_SEARCH, -KEEPER_SEARCH), at.offset(KEEPER_SEARCH, KEEPER_SEARCH, KEEPER_SEARCH)).map { it.immutable() }.filter { feet ->
			level.getBlockState(feet).getCollisionShape(level, feet).isEmpty && level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty &&
				level.getBlockState(feet.below()).isFaceSturdy(level, feet.below(), Direction.UP)
		}.min(compareBy { it.distSqr(at) }).orElse(null) ?: return TestWorld.LOGGER.warn("[SimDivan] no floor for {} at {}", tool.keeperName, at.toShortString())
		val body = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND) ?: return
		val stand = EntityTypes.ARMOR_STAND.create(level, EntitySpawnReason.COMMAND) ?: return
		body.setNoAi(true)
		body.setPersistenceRequired()
		stand.customName = Component.literal("§e${tool.keeperName}")
		stand.isCustomNameVisible = true
		stand.isInvisible = true
		for (entity: LivingEntity in listOf(body, stand)) {
			entity.setPermanentlyInvulnerable(true)
			entity.isNoGravity = true
			entity.snapTo(floor.x + 0.5, floor.y + if (entity === stand) NAME_ABOVE else 0.0, floor.z + 0.5, 0.0f, 0.0f)
			level.addFreshEntity(entity)
			keepers[entity.uuid] = tool
		}
		TestWorld.LOGGER.info("[SimDivan] {} at {}", tool.keeperName, floor.toShortString())
	}

	private const val DETECTOR_SLOT = 4
	private const val KEEPER_SEARCH = 4
	private const val NAME_ABOVE = 0.2
}
