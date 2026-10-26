package de.xclipsen.ircbridge

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

object PickobulusHelperFeature {
	private val predictedBlocks = linkedSetOf<BlockPos>()
	/** Learned chance per predicted block once [PickobulusLearning] has enough uses; empty while the fixed rule is shown. */
	private val learnedChances = HashMap<BlockPos, Double>()
	/**
	 * Outline segments built on tick: x1, y1, z1, x2, y2, z2, packed RGB per segment. Edges shared by two neighbouring
	 * blocks of a flat surface are dropped, so a wall of predicted blocks draws its silhouette instead of every cube.
	 */
	private var outline = FloatArray(0)
	private var outlineColors = IntArray(0)
	private var tickCounter = 0
	private var lastReason = "inactive"
	private var renderIsland = false
	private var lastCenter: BlockPos? = null
	private var lastEye: Vec3? = null
	private var lastLook: Vec3? = null
	private var lastCenterTick = 0L
	private var clientTick = 0L

	fun onTick(client: Minecraft) {
		clientTick++
		val config = XclipsenIrcBridgeClient.instance?.config()
		val island = resolveMiningIsland()
		renderIsland = island != null
		PickobulusLearning.onTick(client, config?.pickaxeAbilityCooldownModuleEnabled == true && config.pickobulusHelperModuleEnabled && island != null)
		if (++tickCounter < UPDATE_INTERVAL_TICKS) return
		tickCounter = 0

		val world = client.level
		val player = client.player
		if (config?.pickaxeAbilityCooldownModuleEnabled != true || !config.pickobulusHelperModuleEnabled) {
			clear("disabled")
			return
		}
		if (world == null || player == null || island == null) {
			clear("outside mining islands")
			return
		}
		if (!hasPickobulus(player.mainHandItem)) {
			clear("not holding Pickobulus tool")
			return
		}
		if (!isPickobulusReady()) {
			clear("ability on cooldown")
			return
		}

		val start = player.eyePosition.add(0.0, RAYCAST_HEIGHT_OFFSET, 0.0)
		val hit = world.clip(
			ClipContext(start, start.add(player.lookAngle.scale(REACH)), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player),
		)
		if (hit.type != HitResult.Type.BLOCK) {
			clear("not looking at a block")
			return
		}

		lastCenter = hit.blockPos.immutable()
		lastEye = start
		lastLook = player.lookAngle
		lastCenterTick = clientTick
		calculate(world::getBlockState, hit.blockPos, island)
		applyLearning(world::getBlockState, hit.blockPos)
		rebuildOutline()
		lastReason = if (learnedChances.isEmpty()) "predicting" else "predicting (learned)"
	}

	fun render(context: LevelRenderContext) {
		if (!renderIsland || outline.isEmpty()) return
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!config.pickaxeAbilityCooldownModuleEnabled || !config.pickobulusHelperModuleEnabled) return

		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		val consumers = context.bufferSource()
		val layer = RenderTypes.lines()
		val consumer = consumers.getBuffer(layer)

		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		val entry = matrices.last()
		val segments = outline
		val colors = outlineColors
		for (segment in colors.indices) {
			val base = segment * 6
			val color = colors[segment]
			XclipsenWorldRenderUtils.drawSegment(
				entry,
				consumer,
				segments[base], segments[base + 1], segments[base + 2], segments[base + 3], segments[base + 4], segments[base + 5],
				((color shr 16) and 0xFF) / 255.0f,
				((color shr 8) and 0xFF) / 255.0f,
				(color and 0xFF) / 255.0f,
				1.0f,
				LINE_WIDTH.toFloat(),
			)
		}
		consumers.endBatch(layer)
		matrices.popPose()
	}

	/** Records the prediction for learning, then drops the outlines the moment Pickobulus is used. */
	fun onAbilityUsed(ability: String) {
		if (!ability.equals("Pickobulus", ignoreCase = true)) return
		val center = lastCenter?.takeIf { clientTick - lastCenterTick <= USE_TARGET_MAX_AGE_TICKS }
		PickobulusLearning.onPickobulusUsed(center, predictedBlocks.toSet(), lastEye, lastLook)
		clear("ability used")
	}

	fun onWorldChange() {
		tickCounter = 0
		lastCenter = null
		clear("world changed")
		PickobulusLearning.onWorldChange()
	}

	fun predictedBlockCount(): Int = if (learnedChances.isEmpty()) predictedBlocks.size else learnedChances.size

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val enabled = config?.pickaxeAbilityCooldownModuleEnabled == true && config.pickobulusHelperModuleEnabled
		return "enabled=$enabled, configured=${config?.pickobulusHelperModuleEnabled == true}, island=${LocationTracker.currentIsland}, resolved=${resolveMiningIsland()}, " +
			"area=${LocationTracker.currentArea.ifBlank { "unknown" }}, predicted=${predictedBlocks.size}, learned=${learnedChances.size}, " +
			"segments=${outlineColors.size}, state=$lastReason, ${PickobulusLearning.statusLine()}, packets=none"
	}

	private fun calculate(stateAt: (BlockPos) -> BlockState, origin: BlockPos, island: IslandType) {
		predictedBlocks.clear()
		val states = Array(CUBE_SIZE) { x ->
			Array(CUBE_SIZE) { y ->
				Array(CUBE_SIZE) { z -> stateAt(origin.offset(x - CUBE_RADIUS, y - CUBE_RADIUS, z - CUBE_RADIUS)) }
			}
		}

		for (x in 1 until CUBE_SIZE - 1) {
			for (y in 1 until CUBE_SIZE - 1) {
				for (z in 1 until CUBE_SIZE - 1) {
					val state = states[x][y][z]
					if (state.isAir || state.`is`(Blocks.BEDROCK) || !isExposed(states, x, y, z)) continue
					val pos = origin.offset(x - CUBE_RADIUS, y - CUBE_RADIUS, z - CUBE_RADIUS)
					if (isBreakable(state, island)) {
						predictedBlocks += pos
					}
				}
			}
		}
	}

	/**
	 * Once enough uses are recorded, every mineable block around the target gets its learned chance, including blocks
	 * the fixed rule leaves out; only blocks above [LEARNED_MIN_CHANCE] are shown.
	 */
	private fun applyLearning(stateAt: (BlockPos) -> BlockState, origin: BlockPos) {
		learnedChances.clear()
		if (!PickobulusLearning.isReady()) return
		for (dx in -LEARNED_RADIUS..LEARNED_RADIUS) for (dy in -LEARNED_RADIUS..LEARNED_RADIUS) for (dz in -LEARNED_RADIUS..LEARNED_RADIUS) {
			val pos = origin.offset(dx, dy, dz)
			val state = stateAt(pos)
			if (state.isAir || state.`is`(Blocks.BEDROCK) || !state.fluidState.isEmpty) continue
			val exposed = FACE_OFFSETS.any { (fx, fy, fz) -> stateAt(pos.offset(fx, fy, fz)).let { it.isAir || it.`is`(Blocks.BEDROCK) } }
			val chance = PickobulusLearning.chance(origin, pos, state, pos in predictedBlocks, exposed) ?: return learnedChances.clear()
			if (chance >= LEARNED_MIN_CHANCE) learnedChances[pos.immutable()] = chance
		}
	}

	/** Merges the outlines of neighbouring blocks with the same colour: interior edges of flat surfaces are skipped. */
	private fun rebuildOutline() {
		val colorOf = HashMap<BlockPos, Int>()
		if (learnedChances.isEmpty()) {
			predictedBlocks.forEach { colorOf[it] = HIGHLIGHT_COLOR }
		} else {
			learnedChances.forEach { (pos, chance) ->
				val bucket = ((chance - LEARNED_MIN_CHANCE) / (1.0 - LEARNED_MIN_CHANCE) * (LEARNED_COLOR_STEPS - 1)).toInt().coerceIn(0, LEARNED_COLOR_STEPS - 1)
				colorOf[pos] = ClientColor.mix(LEARNED_LOW_COLOR, LEARNED_HIGH_COLOR, bucket.toDouble() / (LEARNED_COLOR_STEPS - 1))
			}
		}
		val segments = ArrayList<Float>()
		val colors = ArrayList<Int>()
		val seen = HashSet<Long>()
		for ((pos, color) in colorOf) {
			for (axis in 0..2) for (a in 0..1) for (b in 0..1) {
				// The edge along [axis] that starts at this corner of the block.
				val ex = pos.x + if (axis == 0) 0 else a
				val ey = pos.y + when (axis) { 1 -> 0; 0 -> a; else -> b }
				val ez = pos.z + if (axis == 2) 0 else b
				val key = (BlockPos.asLong(ex, ey, ez) shl 2) or axis.toLong()
				if (!seen.add(key)) continue
				// The four blocks around this edge, in order around it, decide whether it is a visible crease.
				val around = IntArray(4) { index ->
					val u = if (index == 1 || index == 2) 0 else -1
					val v = if (index >= 2) 0 else -1
					val neighbour = when (axis) {
						0 -> BlockPos(ex, ey + u, ez + v)
						1 -> BlockPos(ex + u, ey, ez + v)
						else -> BlockPos(ex + u, ey + v, ez)
					}
					if (colorOf[neighbour] == color) 1 else 0
				}
				val count = around.sum()
				val diagonal = count == 2 && around[0] == around[2]
				if (count == 1 || count == 3 || diagonal) {
					segments += ex.toFloat(); segments += ey.toFloat(); segments += ez.toFloat()
					segments += (ex + if (axis == 0) 1 else 0).toFloat()
					segments += (ey + if (axis == 1) 1 else 0).toFloat()
					segments += (ez + if (axis == 2) 1 else 0).toFloat()
					colors += color
				}
			}
		}
		outline = segments.toFloatArray()
		outlineColors = colors.toIntArray()
	}

	private fun isExposed(states: Array<Array<Array<BlockState>>>, x: Int, y: Int, z: Int): Boolean =
		states[x - 1][y][z].isAir || states[x + 1][y][z].isAir ||
			states[x][y - 1][z].isAir || states[x][y + 1][z].isAir ||
			states[x][y][z - 1].isAir || states[x][y][z + 1].isAir

	private fun isBreakable(state: BlockState, island: IslandType): Boolean {
		return when (island) {
			IslandType.CRYSTAL_HOLLOWS, IslandType.MINESHAFT -> true
			IslandType.DWARVEN_MINES -> if (isInGlaciteTunnels()) state.block in GLACITE_TUNNEL_BLOCKS else state.block in BEDROCK_CONVERSION_BLOCKS
			IslandType.GOLD_MINES, IslandType.DEEP_CAVERNS -> state.block in BEDROCK_CONVERSION_BLOCKS
			else -> false
		}
	}

	private fun isInGlaciteTunnels(): Boolean =
		LocationTracker.currentArea.contains("Glacite Tunnels", ignoreCase = true) ||
			LocationTracker.currentArea.contains("Great Glacite Lake", ignoreCase = true)

	/** The mining island the player is on, also when the scoreboard only names the area; null elsewhere. */
	fun resolveMiningIsland(): IslandType? {
		LocationTracker.currentIsland.takeIf { it in MINING_ISLANDS }?.let { return it }
		return when (LocationTracker.currentModeIdentifier) {
			"mining_1" -> IslandType.GOLD_MINES
			"mining_2" -> IslandType.DEEP_CAVERNS
			"mining_3" -> IslandType.DWARVEN_MINES
			"crystal_hollows" -> IslandType.CRYSTAL_HOLLOWS
			"mineshaft" -> IslandType.MINESHAFT
			else -> miningIslandFromArea(LocationTracker.currentArea)
		}
	}

	private fun miningIslandFromArea(area: String): IslandType? = when {
		area.contains("Mineshaft", ignoreCase = true) -> IslandType.MINESHAFT
		area.contains("Crystal Hollows", ignoreCase = true) -> IslandType.CRYSTAL_HOLLOWS
		area.contains("Dwarven Mines", ignoreCase = true) ||
			area.contains("Glacite Tunnels", ignoreCase = true) ||
			area.contains("Great Glacite Lake", ignoreCase = true) -> IslandType.DWARVEN_MINES
		area.contains("Deep Caverns", ignoreCase = true) -> IslandType.DEEP_CAVERNS
		area.contains("Gold Mine", ignoreCase = true) -> IslandType.GOLD_MINES
		else -> null
	}

	private fun hasPickobulus(stack: net.minecraft.world.item.ItemStack): Boolean =
		stack.get(DataComponents.LORE)?.lines()?.any { it.string.contains("Pickobulus", ignoreCase = true) } == true

	private fun isPickobulusReady(): Boolean {
		val status = PickaxeAbilityCooldownFeature.currentStatus() ?: return false
		return status.name.equals("Pickobulus", ignoreCase = true) && status.ready
	}

	private fun clear(reason: String) {
		predictedBlocks.clear()
		learnedChances.clear()
		outline = FloatArray(0)
		outlineColors = IntArray(0)
		lastReason = reason
	}

	private val STAINED_GLASS_BLOCKS: Set<Block> = setOf(
		Blocks.WHITE_STAINED_GLASS,
		Blocks.ORANGE_STAINED_GLASS,
		Blocks.MAGENTA_STAINED_GLASS,
		Blocks.LIGHT_BLUE_STAINED_GLASS,
		Blocks.YELLOW_STAINED_GLASS,
		Blocks.LIME_STAINED_GLASS,
		Blocks.PINK_STAINED_GLASS,
		Blocks.GRAY_STAINED_GLASS,
		Blocks.LIGHT_GRAY_STAINED_GLASS,
		Blocks.CYAN_STAINED_GLASS,
		Blocks.PURPLE_STAINED_GLASS,
		Blocks.BLUE_STAINED_GLASS,
		Blocks.BROWN_STAINED_GLASS,
		Blocks.GREEN_STAINED_GLASS,
		Blocks.RED_STAINED_GLASS,
		Blocks.BLACK_STAINED_GLASS,
		Blocks.WHITE_STAINED_GLASS_PANE,
		Blocks.ORANGE_STAINED_GLASS_PANE,
		Blocks.MAGENTA_STAINED_GLASS_PANE,
		Blocks.LIGHT_BLUE_STAINED_GLASS_PANE,
		Blocks.YELLOW_STAINED_GLASS_PANE,
		Blocks.LIME_STAINED_GLASS_PANE,
		Blocks.PINK_STAINED_GLASS_PANE,
		Blocks.GRAY_STAINED_GLASS_PANE,
		Blocks.LIGHT_GRAY_STAINED_GLASS_PANE,
		Blocks.CYAN_STAINED_GLASS_PANE,
		Blocks.PURPLE_STAINED_GLASS_PANE,
		Blocks.BLUE_STAINED_GLASS_PANE,
		Blocks.BROWN_STAINED_GLASS_PANE,
		Blocks.GREEN_STAINED_GLASS_PANE,
		Blocks.RED_STAINED_GLASS_PANE,
		Blocks.BLACK_STAINED_GLASS_PANE,
	)
	private val BEDROCK_CONVERSION_BLOCKS: Set<Block> = setOf(
		Blocks.STONE,
		Blocks.COBBLESTONE,
		Blocks.POLISHED_DIORITE,
		Blocks.PRISMARINE,
		Blocks.PRISMARINE_BRICKS,
		Blocks.DARK_PRISMARINE,
		Blocks.CYAN_TERRACOTTA,
		Blocks.LIGHT_BLUE_WOOL,
		Blocks.GRAY_WOOL,
		Blocks.LAPIS_BLOCK,
		Blocks.GOLD_BLOCK,
		Blocks.IRON_BLOCK,
		Blocks.DIAMOND_BLOCK,
		Blocks.EMERALD_BLOCK,
		Blocks.REDSTONE_BLOCK,
		Blocks.COAL_BLOCK,
		Blocks.QUARTZ_BLOCK,
		Blocks.GOLD_ORE,
		Blocks.IRON_ORE,
		Blocks.COAL_ORE,
		Blocks.LAPIS_ORE,
		Blocks.REDSTONE_ORE,
		Blocks.DIAMOND_ORE,
		Blocks.EMERALD_ORE,
		Blocks.NETHER_QUARTZ_ORE,
		Blocks.NETHERRACK,
		Blocks.GLOWSTONE,
		Blocks.OBSIDIAN,
		Blocks.END_STONE,
	) + STAINED_GLASS_BLOCKS
	private val GLACITE_TUNNEL_BLOCKS: Set<Block> = setOf(
		Blocks.PACKED_ICE,
		Blocks.POLISHED_DIORITE,
		Blocks.INFESTED_STONE,
		Blocks.LIGHT_GRAY_CARPET,
		Blocks.PRISMARINE,
		Blocks.PRISMARINE_BRICKS,
		Blocks.DARK_PRISMARINE,
		Blocks.LIGHT_BLUE_WOOL,
		Blocks.GRAY_WOOL,
		Blocks.CYAN_TERRACOTTA,
		Blocks.BROWN_TERRACOTTA,
		Blocks.TERRACOTTA,
		Blocks.SMOOTH_RED_SANDSTONE,
		Blocks.INFESTED_COBBLESTONE,
		Blocks.CLAY,
	) + STAINED_GLASS_BLOCKS
	private val MINING_ISLANDS = setOf(
		IslandType.GOLD_MINES,
		IslandType.DEEP_CAVERNS,
		IslandType.DWARVEN_MINES,
		IslandType.CRYSTAL_HOLLOWS,
		IslandType.MINESHAFT,
	)
	private const val UPDATE_INTERVAL_TICKS = 2
	private const val CUBE_SIZE = 8
	private const val CUBE_RADIUS = 4
	private const val REACH = 20.0
	private const val RAYCAST_HEIGHT_OFFSET = 0.53625
	private const val LINE_WIDTH = 2.0
	private const val USE_TARGET_MAX_AGE_TICKS = 10L
	private const val LEARNED_RADIUS = 4
	private const val LEARNED_MIN_CHANCE = 0.3
	private const val LEARNED_COLOR_STEPS = 4
	private val FACE_OFFSETS = listOf(Triple(1, 0, 0), Triple(-1, 0, 0), Triple(0, 1, 0), Triple(0, -1, 0), Triple(0, 0, 1), Triple(0, 0, -1))
	// Feature-specific light blue keeps predicted Pickobulus blocks distinct from other ESP modules; the learned
	// preview grades the same blue towards white for blocks that almost always break.
	private const val HIGHLIGHT_COLOR = 0x55FFFF
	private const val LEARNED_LOW_COLOR = 0x2E8BFF
	private const val LEARNED_HIGH_COLOR = 0xE6FFFF
}
