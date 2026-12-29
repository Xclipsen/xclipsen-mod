package de.xclipsen.testmod

import de.xclipsen.ircbridge.automation.EtherwarpRays
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.util.Mth
import net.minecraft.world.entity.Relative
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.block.BannerBlock
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.CarpetBlock
import net.minecraft.world.level.block.ComparatorBlock
import net.minecraft.world.level.block.FenceBlock
import net.minecraft.world.level.block.FlowerPotBlock
import net.minecraft.world.level.block.LadderBlock
import net.minecraft.world.level.block.LeverBlock
import net.minecraft.world.level.block.PressurePlateBlock
import net.minecraft.world.level.block.RedstoneTorchBlock
import net.minecraft.world.level.block.RepeaterBlock
import net.minecraft.world.level.block.SignBlock
import net.minecraft.world.level.block.SkullBlock
import net.minecraft.world.level.block.SlabBlock
import net.minecraft.world.level.block.SnowLayerBlock
import net.minecraft.world.level.block.StainedGlassPaneBlock
import net.minecraft.world.level.block.StairBlock
import net.minecraft.world.level.block.TripWireHookBlock
import net.minecraft.world.level.block.VineBlock
import net.minecraft.world.level.block.WallBannerBlock
import net.minecraft.world.level.block.WallSkullBlock
import net.minecraft.world.level.block.WeightedPressurePlateBlock
import net.minecraft.world.level.block.piston.PistonHeadBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.SlabType
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sign

/** Aspect of the Void (Etherwarp / Instant Transmission) and the per-player mana pool. */
object AotvSimulation {
	// Measured from the user's Hypixel action bar: max 1,362 mana, +38 once per second,
	// Ether Transwarp −81 and Instant Transmission −21 after their mana-cost reductions.
	// SimSettings.INFINITE_MANA and SimSettings.MANA_REGEN adjust the pool for tests.
	const val MAX_MANA = 1362
	const val MANA_REGEN_PER_PULSE = 38.0
	private const val MANA_REGEN_INTERVAL = 20
	private const val ACTION_BAR_INTERVAL = 10
	const val ETHERWARP_COST = 81
	private const val TRANSMISSION_COST = 21
	private const val DISPLAY_HEALTH = 2404
	private const val DISPLAY_DEFENSE = 321
	private const val ETHERWARP_BASE_RANGE = 57
	private const val TRANSMISSION_BASE_RANGE = 8
	private const val SNEAK_EYE_HEIGHT = 1.27
	private const val STAND_EYE_HEIGHT = 1.62
	private const val MAX_RAY_STEPS = 1000
	/** Two planes crossed this close to each other (blocks along the ray) are crossed at their edge. */
	private const val EDGE_TOUCH = 1.0E-4

	private val mana = HashMap<UUID, Double>()
	private val lastUseTick = HashMap<UUID, Int>()

	fun reset() {
		mana.clear()
		lastUseTick.clear()
	}

	private val maxMana: Int get() = SimSettings.MAX_MANA.value

	fun mana(player: ServerPlayer): Int = (mana[player.uuid] ?: maxMana.toDouble()).coerceAtMost(maxMana.toDouble()).toInt()

	fun setMana(player: ServerPlayer, value: Int) {
		mana[player.uuid] = value.coerceIn(0, maxMana).toDouble()
	}

	fun tick(server: MinecraftServer) {
		val sendBar = server.tickCount % ACTION_BAR_INTERVAL == 0
		val regen = server.tickCount % MANA_REGEN_INTERVAL == 0
		val infinite = SimSettings.INFINITE_MANA.value
		val regenPerPulse = MANA_REGEN_PER_PULSE * SimSettings.MANA_REGEN.value
		for (player in server.playerList.players) {
			val current = mana[player.uuid] ?: maxMana.toDouble()
			val next = when {
				infinite -> maxMana.toDouble()
				regen -> minOf(maxMana.toDouble(), current + regenPerPulse)
				else -> minOf(maxMana.toDouble(), current)
			}
			mana[player.uuid] = next
			if (sendBar) {
				// The Rift shows its time there and leaves the health to the hearts.
				val left = MobSimulation.riftClock?.let { "§a§l${it}ф Left" } ?: "§c${grouped(DISPLAY_HEALTH)}/${grouped(DISPLAY_HEALTH)}❤     §a$DISPLAY_DEFENSE❈ Defense"
				val bar = "$left     §b${grouped(next.toInt())}/${grouped(maxMana)}✎ Mana"
				player.sendSystemMessage(Component.literal(bar), true)
			}
		}
	}

	/**
	 * The player state the click was sent with. With [SimSettings.INPUT_LATENCY] the server acts on it a few ticks
	 * later, after the player moved on, so the teleport snaps them back to where the click aimed, as on Hypixel.
	 */
	private class UseInput(val feet: Vec3, val look: Vec3, val yaw: Float, val pitch: Float, val sneaking: Boolean, val tuned: Int)

	/**
	 * Handles one right-click with the AOTV. The client sends both a use-on-block and a use-item packet for
	 * some clicks, so only the first call per player and server tick does anything.
	 */
	fun use(player: ServerPlayer, stack: ItemStack) {
		val tick = player.level().server.tickCount
		if (lastUseTick.put(player.uuid, tick) == tick) return
		val input = UseInput(
			player.position(), hypixelLook(player), player.yRot, player.xRot, player.isShiftKeyDown, SkyblockItems.tunedTransmission(stack),
		)
		val label = if (input.sneaking) "etherwarp" else "instant transmission"
		InputLatency.submit(player, label) { target, delay ->
			TravelSimulation.refusal(target)?.let { reason ->
				TestWorld.LOGGER.info("[HideonleafSim] {} of {} silently refused: {}", label, target.plainTextName, reason)
				return@submit
			}
			if (input.sneaking) etherwarp(target, input, delay) else instantTransmission(target, input, delay)
		}
	}

	/** Hypixel casts a click with exact sines, not with vanilla's table ([EtherwarpRays.look]). */
	private fun hypixelLook(player: ServerPlayer): Vec3 = EtherwarpRays.look(player.yRot, player.xRot).let { Vec3(it[0], it[1], it[2]) }

	/** Hypixel shows thousands separators, e.g. "1,362". */
	private fun grouped(value: Int): String = "%,d".format(java.util.Locale.ROOT, value)

	fun hasMana(player: ServerPlayer, cost: Int): Boolean {
		if (SimSettings.INFINITE_MANA.value || mana(player) >= cost) return true
		player.sendSystemMessage(Component.literal("§cYou do not have enough mana to do this!"))
		TestWorld.LOGGER.info("[HideonleafSim] {} lacks mana ({} < {})", player.plainTextName, mana(player), cost)
		return false
	}

	fun spend(player: ServerPlayer, cost: Int) {
		if (SimSettings.INFINITE_MANA.value) return
		mana[player.uuid] = (mana(player) - cost).toDouble()
	}

	// ── Etherwarp ───────────────────────────────────────────────────────

	private fun etherwarp(player: ServerPlayer, input: UseInput, delay: Int) {
		if (!hasMana(player, ETHERWARP_COST)) return
		val level = player.level()
		val eye = input.feet.add(0.0, SNEAK_EYE_HEIGHT, 0.0)
		val range = ETHERWARP_BASE_RANGE + input.tuned
		val end = eye.add(input.look.scale(range.toDouble()))
		val context = useContext(player, input, eye, range, delay)
		val edgeMiss = if (SimSettings.WARP_EDGE_MISS.value > 0.0) TravelSimulation::missesAtEdge else null
		when (val result = traceEtherwarp(level, eye, end, edgeMiss) { level.isLoaded(it) }) {
			is EtherwarpResult.NoTarget, is EtherwarpResult.Blocked -> {
				player.sendSystemMessage(Component.literal("§cNo valid etherwarp target!"))
				TestWorld.LOGGER.info("[HideonleafSim] Etherwarp {} failed: {} | {}", player.plainTextName, result, context)
			}
			is EtherwarpResult.Target -> {
				spend(player, ETHERWARP_COST)
				val destination = Vec3(result.hit.x + 0.5, result.feetY.toDouble(), result.hit.z + 0.5)
				TravelSimulation.onWarp(player)
				teleport(player, destination)
				TestWorld.LOGGER.info(
					"[HideonleafSim] Etherwarp {} -> {} (hit {} {} at {} blocks) | {}",
					player.plainTextName, destination, blockText(result.hit), result.block, "%.2f".format(result.distance), context,
				)
			}
		}
	}

	sealed interface EtherwarpResult {
		data class NoTarget(val reason: String) : EtherwarpResult
		data class Blocked(val hit: String, val block: String, val clearance: String) : EtherwarpResult
		data class Target(val hit: BlockPos, val feetY: Int, val block: String, val distance: Double) : EtherwarpResult
	}

	/** Everything the server used for a teleport, so a failed bot click can be reconstructed from the log. */
	private fun useContext(player: ServerPlayer, input: UseInput, eye: Vec3, range: Int, delay: Int): String =
		"feet ${vec(input.feet)} eye ${vec(eye)} yaw ${"%.1f".format(input.yaw)} pitch ${"%.1f".format(input.pitch)} " +
			"sneak ${input.sneaking} range $range mana ${mana(player)}" +
			if (delay > 0) " latency $delay ticks (feet now ${vec(player.position())})" else ""

	private fun vec(v: Vec3): String = "(%.2f, %.2f, %.2f)".format(java.util.Locale.ROOT, v.x, v.y, v.z)

	private fun blockText(pos: BlockPos): String = "${pos.x}, ${pos.y}, ${pos.z}"

	private fun blockId(state: BlockState): String = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.block).path

	/**
	 * Axis (0 x, 1 y, 2 z) of the next plane the ray crosses, given where on the ray it meets the next plane of each. Within
	 * [touch] of each other two planes are crossed at the edge they form, and the ray may take the other cell there:
	 * [strays] says so for the axis of a cell beside the usual one.
	 */
	fun nextAxis(toX: Double, toY: Double, toZ: Double, touch: Double, strays: (axis: Int) -> Boolean): Int {
		val first = if (toX <= toY && toX <= toZ) 0 else if (toY <= toZ) 1 else 2
		if (touch <= 0.0) return first
		val at = minOf(toX, toY, toZ)
		return (0..2).firstOrNull { axis ->
			axis != first && (if (axis == 0) toX else if (axis == 1) toY else toZ) - at <= touch && strays(axis)
		} ?: first
	}

	/**
	 * Integer DDA voxel walk; entities never block. The first non-passable block is the target. Where the line touches the
	 * edge of a block beside it, [edgeMiss] says whether it goes into that block, as on Hypixel (null: always past it).
	 */
	fun traceEtherwarp(level: BlockGetter, start: Vec3, end: Vec3, edgeMiss: (() -> Boolean)?, loaded: (BlockPos) -> Boolean): EtherwarpResult {
		val dirX = end.x - start.x
		val dirY = end.y - start.y
		val dirZ = end.z - start.z
		val stepX = sign(dirX).toInt()
		val stepY = sign(dirY).toInt()
		val stepZ = sign(dirZ).toInt()
		val invX = if (dirX != 0.0) 1.0 / dirX else Double.MAX_VALUE
		val invY = if (dirY != 0.0) 1.0 / dirY else Double.MAX_VALUE
		val invZ = if (dirZ != 0.0) 1.0 / dirZ else Double.MAX_VALUE
		val deltaX = abs(invX * stepX)
		val deltaY = abs(invY * stepY)
		val deltaZ = abs(invZ * stepZ)

		var x = Mth.floor(start.x)
		var y = Mth.floor(start.y)
		var z = Mth.floor(start.z)
		val endX = Mth.floor(end.x)
		val endY = Mth.floor(end.y)
		val endZ = Mth.floor(end.z)
		var tMaxX = abs((x + max(stepX, 0) - start.x) * invX)
		var tMaxY = abs((y + max(stepY, 0) - start.y) * invY)
		var tMaxZ = abs((z + max(stepZ, 0) - start.z) * invZ)
		val touch = if (edgeMiss != null) EDGE_TOUCH / start.distanceTo(end) else 0.0

		val pos = BlockPos.MutableBlockPos()
		val beside = BlockPos.MutableBlockPos()
		repeat(MAX_RAY_STEPS) {
			pos.set(x, y, z)
			if (!loaded(pos)) return EtherwarpResult.NoTarget("unloaded chunk at ${blockText(pos)} after ${"%.1f".format(start.distanceTo(Vec3.atCenterOf(pos)))} blocks")
			val state = level.getBlockState(pos)
			if (!passable(state, level, pos)) {
				val shape = state.getCollisionShape(level, pos)
				val top = if (shape.isEmpty) 0.0 else shape.max(Direction.Axis.Y)
				val feetY = y + max(1, ceil(top).toInt())
				val feet = BlockPos(x, feetY, z)
				val head = feet.above()
				val feetState = level.getBlockState(feet)
				val headState = level.getBlockState(head)
				if (blocksClearance(feetState, level, feet) || blocksClearance(headState, level, head)) {
					return EtherwarpResult.Blocked(blockText(pos), blockId(state), "feet ${blockId(feetState)} head ${blockId(headState)}")
				}
				return EtherwarpResult.Target(pos.immutable(), feetY, blockId(state), start.distanceTo(Vec3.atCenterOf(pos)))
			}
			if (x == endX && y == endY && z == endZ) {
				return EtherwarpResult.NoTarget("ray ended at ${blockText(pos)} (${blockId(state)}) after ${"%.1f".format(start.distanceTo(end))} blocks without a solid block")
			}
			val axis = nextAxis(tMaxX, tMaxY, tMaxZ, touch) {
				beside.set(if (it == 0) x + stepX else x, if (it == 1) y + stepY else y, if (it == 2) z + stepZ else z)
				!passable(level.getBlockState(beside), level, beside) && edgeMiss?.invoke() == true
			}
			when (axis) {
				0 -> {
					tMaxX += deltaX
					x += stepX
				}
				1 -> {
					tMaxY += deltaY
					y += stepY
				}
				else -> {
					tMaxZ += deltaZ
					z += stepZ
				}
			}
		}
		return EtherwarpResult.NoTarget("ray gave up after $MAX_RAY_STEPS voxels")
	}

	/**
	 * Thin blocks with an empty collision shape that Hypixel still treats as a valid target (vines too, like the mod's
	 * WarpBlocks: the ray stops on them, they never block a landing above another target).
	 */
	private fun isThinTarget(state: BlockState): Boolean = when (state.block) {
		is SignBlock, is BannerBlock, is WallBannerBlock, is TripWireHookBlock,
		is PressurePlateBlock, is WeightedPressurePlateBlock, is VineBlock -> true
		else -> false
	}

	private fun passable(state: BlockState, level: BlockGetter, pos: BlockPos): Boolean {
		if (isThinTarget(state)) return false
		return when (state.block) {
			is ButtonBlock, is SkullBlock, is WallSkullBlock, is LadderBlock, is FlowerPotBlock,
			is LeverBlock, is RepeaterBlock, is ComparatorBlock, is RedstoneTorchBlock, is PistonHeadBlock -> true
			// Every snow layer stops the ray, also a single one without collision (live 2026-12-24): landing on top of it.
			is SnowLayerBlock -> false
			else -> state.getCollisionShape(level, pos).isEmpty
		}
	}

	private fun blocksClearance(state: BlockState, level: BlockGetter, pos: BlockPos): Boolean {
		if (isThinTarget(state)) return false
		return when (state.block) {
			is SkullBlock, is WallSkullBlock, is FlowerPotBlock, is LadderBlock, is RepeaterBlock, is ComparatorBlock -> true
			else -> !passable(state, level, pos)
		}
	}

	// ── Instant Transmission ──────────────────────────────────────────

	/**
	 * Like Hypixel: teleports up to 8 + tuned blocks ahead; when an obstacle shortens the jump the player still
	 * lands on the last valid step and gets "There are blocks in the way!". Mana is only spent on a teleport.
	 */
	private fun instantTransmission(player: ServerPlayer, input: UseInput, delay: Int) {
		if (!hasMana(player, TRANSMISSION_COST)) return
		val range = TRANSMISSION_BASE_RANGE + input.tuned
		val eyeHeight = if (input.sneaking) SNEAK_EYE_HEIGHT else STAND_EYE_HEIGHT
		val context = useContext(player, input, input.feet.add(0.0, eyeHeight, 0.0), range, delay)
		val result = TransmissionPredictor(player).predict(input.feet, eyeHeight, input.look, range)
		if (result.shortened) player.sendSystemMessage(Component.literal("§cThere are blocks in the way!"))
		val landing = result.landing
		if (landing == null) {
			TestWorld.LOGGER.info("[HideonleafSim] Instant Transmission {} blocked right away, no teleport | {}", player.plainTextName, context)
			return
		}
		spend(player, TRANSMISSION_COST)
		TravelSimulation.onWarp(player)
		teleport(player, landing)
		TestWorld.LOGGER.info(
			"[HideonleafSim] Instant Transmission {} -> {} ({} of {} blocks{}) | {}",
			player.plainTextName, vec(landing), result.steps, range, if (result.shortened) ", shortened" else "", context,
		)
	}

	/** The right click of a Hyperion: up to [range] blocks ahead as the AOTV goes, not at all with the floor right below the look, and then [blow]. */
	fun witherImpact(player: ServerPlayer, cost: Int, range: Int, blow: (ServerPlayer) -> Unit) {
		val feet = player.position()
		val look = hypixelLook(player)
		InputLatency.submit(player, "wither impact") { target, _ ->
			if (!hasMana(target, cost)) return@submit
			spend(target, cost)
			TransmissionPredictor(target).predict(feet, STAND_EYE_HEIGHT, look, range).landing?.let {
				TravelSimulation.onWarp(target)
				teleport(target, it)
			}
			blow(target)
		}
	}

	private class TransmissionResult(val landing: Vec3?, val steps: Int, val shortened: Boolean)

	/**
	 * Landing model after shizo's `AotvUtils.predictTeleport`: a fine ray pass finds where partial shapes cut the
	 * range, then each whole-block step is centered on its block (feet at the floor of the step point), needs a
	 * clear landing ray from the eye and a collision-free 0.6×1.8 body, may drop one block onto the floor below,
	 * and the march stops at the first obstruction.
	 */
	private class TransmissionPredictor(private val player: ServerPlayer) {
		private val level = player.level()
		private val cells = HashMap<Long, Cell>()

		private class Cell(
			val boxes: List<AABB>,
			val passable: Boolean,
			val fullCube: Boolean,
			/** Bottom slabs, panes, stairs, fences: the fine ray only stops when it is inside the shape. */
			val rayPassesOutsideShape: Boolean,
			/** Partial shapes the landing ray collides with (chests, slabs, stairs, end portal frames). */
			val landingShape: Boolean,
		)

		private fun cell(pos: BlockPos): Cell = cells.getOrPut(pos.asLong()) {
			if (!level.isLoaded(pos)) return@getOrPut Cell(listOf(AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)), false, true, false, false)
			val state = level.getBlockState(pos)
			val block = state.block
			val boxes = if (block is CarpetBlock) emptyList() else state.getCollisionShape(level, pos).toAabbs()
			val passable = boxes.isEmpty() || block is LadderBlock || block is SnowLayerBlock
			val fullCube = boxes.any { it.minX == 0.0 && it.minY == 0.0 && it.minZ == 0.0 && it.maxX == 1.0 && it.maxY == 1.0 && it.maxZ == 1.0 }
			val bottomSlab = block is SlabBlock && state.getValue(SlabBlock.TYPE) == SlabType.BOTTOM
			val pane = state.`is`(Blocks.GLASS_PANE) || block is StainedGlassPaneBlock
			Cell(
				boxes,
				passable,
				fullCube,
				bottomSlab || pane || block is StairBlock || block is FenceBlock,
				state.`is`(Blocks.CHEST) || state.`is`(Blocks.TRAPPED_CHEST) || state.`is`(Blocks.ENDER_CHEST) ||
					state.`is`(Blocks.END_PORTAL_FRAME) || block is SlabBlock || block is StairBlock,
			)
		}

		fun predict(feet: Vec3, eyeHeight: Double, direction: Vec3, range: Int): TransmissionResult {
			val eye = feet.add(0.0, eyeHeight, 0.0)

			// Fine pass: partial shapes the ray actually enters cut the usable range.
			var reach = range
			for (i in 0..range * 100) {
				val t = i / 100.0
				val point = eye.add(direction.scale(t))
				val pos = BlockPos.containing(point)
				val cell = cell(pos)
				if (cell.passable || cell.fullCube) continue
				val inside = cell.boxes.any { placed(it, pos).contains(point.x, point.y, point.z) }
				if (!cell.rayPassesOutsideShape || inside) {
					reach = Mth.floor(t)
					break
				}
			}

			var landing: Vec3? = null
			var steps = 0
			var closeFloorY: Double? = null
			for (step in 1..reach) {
				val point = eye.add(direction.scale(step.toDouble()))
				val x = Mth.floor(point.x) + 0.5
				var y = Mth.floor(point.y).toDouble()
				val z = Mth.floor(point.z) + 0.5
				val target = BlockPos.containing(x, y, z)
				if (landingRayBlocked(eye, Vec3.atCenterOf(target))) break
				val floorY = closeFloorY
				if (floorY != null && y < floorY) break

				val below = cell(BlockPos.containing(x, y - 1.0, z))
				if (!below.passable && below.fullCube && bodyFree(x, y, z) && point.y - y < 0.31) closeFloorY = y
				if (below.passable && bodyFree(x, y - 1.0, z) && !landingRayBlocked(eye, Vec3.atCenterOf(target.below()))) {
					y -= 1.0
				}
				if (!bodyFree(x, y, z)) break
				landing = Vec3(x, y, z)
				steps = step
			}
			return TransmissionResult(landing, steps, steps < range)
		}

		private fun placed(box: AABB, pos: BlockPos): AABB = box.move(pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble())

		private fun bodyFree(x: Double, y: Double, z: Double): Boolean =
			level.noBlockCollision(player, AABB(x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3))

		/** Full cubes always block the landing ray; listed partial shapes block it where the segment crosses them. */
		private fun landingRayBlocked(start: Vec3, end: Vec3): Boolean =
			BlockGetter.traverseBlocks<Boolean, Unit>(start, end, Unit, { _, pos ->
				val cell = cell(pos)
				when {
					cell.passable -> null
					cell.fullCube -> true
					cell.landingShape && cell.boxes.any { box ->
						val placedBox = placed(box, pos)
						placedBox.contains(start.x, start.y, start.z) || placedBox.clip(start, end).isPresent
					} -> true
					else -> null
				}
			}, { false }) == true
	}

	/** Teleports keeping the client's yaw/pitch (relative rotation), resetting velocity and fall distance. */
	fun teleport(player: ServerPlayer, destination: Vec3) {
		player.teleportTo(player.level(), destination.x, destination.y, destination.z, Relative.ROTATION, 0f, 0f, false)
		player.resetFallDistance()
	}
}
