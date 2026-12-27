package de.xclipsen.ircbridge

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

object PickobulusHelperFeature {
	private val geometryBuffers = XclipsenGeometryBuffers()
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
	// The target at the moment the use key went down while Pickobulus was ready; the chat message arrives a few ticks
	// later, after the crosshair may already have moved on.
	private var useKeyWasDown = false
	private var throwCenter: BlockPos? = null
	private var throwEye: Vec3? = null
	private var throwLook: Vec3? = null
	private var throwPredicted: Set<BlockPos> = emptySet()
	private var throwTick = 0L

	fun onTick(client: Minecraft) {
		clientTick++
		val config = XclipsenIrcBridgeClient.instance?.config()
		val island = resolveMiningIsland()
		renderIsland = island != null
		val enabled = config?.pickaxeAbilityCooldownModuleEnabled == true && config.pickobulusHelperModuleEnabled && island != null
		PickobulusLearning.onTick(client, enabled)
		val useKeyDown = client.options.keyUse.isDown
		if (enabled && useKeyDown && !useKeyWasDown) captureThrow(client)
		useKeyWasDown = useKeyDown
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

		val start = throwStart(player)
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
		calculate(world::getBlockState, hit.blockPos, predictedBlocks)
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
		val consumers = geometryBuffers.begin(context)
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
		matrices.popPose()
	}

	/** Records the prediction for learning, then drops the outlines the moment Pickobulus is used. */
	fun onAbilityUsed(ability: String) {
		if (!ability.equals("Pickobulus", ignoreCase = true)) return
		val thrown = throwCenter?.takeIf { clientTick - throwTick <= THROW_MAX_AGE_TICKS }
		if (thrown != null) {
			PickobulusLearning.onPickobulusUsed(thrown, throwPredicted, throwEye, throwLook)
		} else {
			val center = lastCenter?.takeIf { clientTick - lastCenterTick <= USE_TARGET_MAX_AGE_TICKS }
			PickobulusLearning.onPickobulusUsed(center, predictedBlocks.toSet(), lastEye, lastLook)
		}
		throwCenter = null
		clear("ability used")
	}

	/** Remembers where the crosshair pointed when the use key went down with Pickobulus ready in hand. */
	private fun captureThrow(client: Minecraft) {
		val world = client.level ?: return
		val player = client.player ?: return
		if (!isReadyInHand(player)) return
		val start = throwStart(player)
		val hit = world.clip(
			ClipContext(start, start.add(player.lookAngle.scale(REACH)), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player),
		)
		if (hit.type != HitResult.Type.BLOCK) return
		val predicted = linkedSetOf<BlockPos>()
		calculate(world::getBlockState, hit.blockPos, predicted)
		throwCenter = hit.blockPos.immutable()
		throwEye = start
		throwLook = player.lookAngle
		throwPredicted = predicted
		throwTick = clientTick
	}

	fun onWorldChange() {
		tickCounter = 0
		lastCenter = null
		throwCenter = null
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

	/** Where the Pickobulus throw starts: the crosshair ray from a little above the eye, up to [THROW_REACH] blocks. */
	internal fun throwStart(player: Player): Vec3 = player.eyePosition.add(0.0, RAYCAST_HEIGHT_OFFSET, 0.0)

	/** Whether [player] holds a Pickobulus tool with the ability ready. */
	internal fun isReadyInHand(player: Player): Boolean = hasPickobulus(player.mainHandItem) && isPickobulusReady()

	/**
	 * The fixed prediction of a Pickobulus thrown at [origin]: every SkyBlock ore offset -3 to +2 from it on each axis
	 * with a face touching air.
	 */
	internal fun calculate(stateAt: (BlockPos) -> BlockState, origin: BlockPos, into: MutableSet<BlockPos>) {
		into.clear()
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
					if (isBreakable(state)) {
						into += pos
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
		if (!learnedChances(stateAt, origin, predictedBlocks, LEARNED_MIN_CHANCE, learnedChances)) learnedChances.clear()
	}

	/**
	 * Learned chance of every SkyBlock ore around [origin] (at least [minChance]) to break when Pickobulus hits it, into
	 * [into]; [predicted] is the fixed prediction ([calculate]). False while [PickobulusLearning] has too few uses.
	 */
	internal fun learnedChances(stateAt: (BlockPos) -> BlockState, origin: BlockPos, predicted: Set<BlockPos>, minChance: Double, into: MutableMap<BlockPos, Double>): Boolean {
		if (!PickobulusLearning.isReady()) return false
		for (dx in -LEARNED_RADIUS..LEARNED_RADIUS) for (dy in -LEARNED_RADIUS..LEARNED_RADIUS) for (dz in -LEARNED_RADIUS..LEARNED_RADIUS) {
			val pos = origin.offset(dx, dy, dz)
			val state = stateAt(pos)
			if (HypixelOres.family(state) == null) continue
			val exposed = FACE_OFFSETS.any { (fx, fy, fz) -> stateAt(pos.offset(fx, fy, fz)).let { it.isAir || it.`is`(Blocks.BEDROCK) } }
			val chance = PickobulusLearning.chance(origin, pos, state, pos in predicted, exposed) ?: return false
			if (chance >= minChance) into[pos.immutable()] = chance
		}
		return true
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

	/** SkyBlock ores and gemstones on this island (see [HypixelOres]); stone, Hard Stone and decoration are left out. */
	private fun isBreakable(state: BlockState): Boolean = HypixelOres.family(state) != null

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
	internal const val THROW_REACH = REACH
	internal const val RAYCAST_HEIGHT_OFFSET = 0.53625
	private const val LINE_WIDTH = 2.0
	private const val USE_TARGET_MAX_AGE_TICKS = 10L
	private const val THROW_MAX_AGE_TICKS = 40L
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
