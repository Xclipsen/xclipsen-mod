package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.RegistryAccess
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.server.Bootstrap
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.repository.ServerPacksSource
import net.minecraft.server.packs.resources.MultiPackResourceManager
import net.minecraft.tags.BlockTags
import net.minecraft.tags.TagLoader
import net.minecraft.world.item.Item
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.CollisionGetter
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FenceGateBlock
import net.minecraft.world.level.block.LadderBlock
import net.minecraft.world.level.block.TrapDoorBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sign

/** A small world of real block states (air unless set). [cells] is what the walker sees of it, a [BlockBody] what is there. */
internal open class BlockWorld : BlockGetter {
	private val blocks = Long2ObjectOpenHashMap<BlockState>()
	private val air = Blocks.AIR.defaultBlockState()

	/** The same blocks as the walker reads them. */
	val cells = WarpCells { x, y, z -> info(state(x, y, z)) }

	open fun state(x: Int, y: Int, z: Int): BlockState = blocks.get(BlockPos.asLong(x, y, z)) ?: air

	fun set(x: Int, y: Int, z: Int, state: BlockState): BlockWorld {
		blocks.put(BlockPos.asLong(x, y, z), state)
		return this
	}

	fun box(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int, state: BlockState): BlockWorld {
		for (x in x0..x1) for (y in y0..y1) for (z in z0..z1) set(x, y, z, state)
		return this
	}

	override fun getBlockState(pos: BlockPos): BlockState = state(pos.x, pos.y, pos.z)
	override fun getFluidState(pos: BlockPos): FluidState = getBlockState(pos).fluidState
	override fun getBlockEntity(pos: BlockPos): BlockEntity? = null
	override fun getHeight(): Int = 384
	override fun getMinY(): Int = -64

	companion object {
		private val infos = IdentityHashMap<BlockState, WarpBlockInfo>()

		/** The walker's reading of a state; not over [WarpBlocks.id], which has no room for every state of the game. */
		fun info(state: BlockState): WarpBlockInfo = infos.getOrPut(state) { WarpBlocks.classify(state) }

		/** The game's blocks with their tags (water, lava, what can be climbed), which only a server sends otherwise. */
		fun boot() = booted

		private val booted: Unit by lazy {
			SharedConstants.tryDetectVersion()
			Bootstrap.bootStrap()
			val resources = MultiPackResourceManager(PackType.SERVER_DATA, listOf(ServerPacksSource.createVanillaPackSource().fullResources()))
			TagLoader.loadTagsForExistingRegistries(resources, RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY)).forEach { it.apply() }
		}
	}
}

/**
 * A player body with the game's own movement (26.3 `LivingEntity.travelInAir`, `Entity.move` and `Entity.collide`) on real
 * block shapes: walls, steps up to [stepHeight], jumps, sneaking at edges, ladders and vines, and what a block does to a
 * body in or on it ([BlockEffects]: cobwebs, soul sand, honey, slime, ice). [WalkBody] knows only the top of a block and
 * is quicker; this one is for the shapes. Not in here: swimming ([wet] says that the body is in a fluid), entities, damage
 * ([hurt] says that the body touched something harmful).
 */
internal class BlockBody(
	private val world: BlockWorld, var x: Double, var y: Double, var z: Double, private val speedAttribute: Double,
	var stepHeight: Double = WalkPhysics.VANILLA_STEP_HEIGHT, private val gravity: Double = WalkPhysics.VANILLA_GRAVITY,
	private val jumpStrength: Double = WalkPhysics.VANILLA_JUMP_STRENGTH, private val jumpBoost: Int = 0,
) {
	var vx = 0.0
	var vy = 0.0
	var vz = 0.0
	var onGround = true
		private set
	/** The keys push against something: vanilla's `horizontalCollision`. */
	var pushes = false
		private set
	var yaw = 0.0f
	var sprinting = false
		private set
	/** The body touched something harmful, a portal, a fluid in its last tick. */
	var hurt = false
		private set
	var left = false
		private set
	var wet = false
		private set
	/** The last block that did something to the body, for messages. */
	var touched: BlockState? = null
		private set

	private var height = STANDING
	private var sneaking = false
	private var stuckX = 0.0
	private var stuckY = 0.0
	private var jumpDelay = 0
	private val pos = BlockPos.MutableBlockPos()

	val speed: Double get() = speedAttribute * if (sprinting) WalkSteering.SPRINT_FACTOR else 1.0

	/** Friction of the ground under the feet, as the walker reads it. */
	val friction: Double get() = below().block.friction.toDouble()

	private val context = object : CollisionContext {
		override fun isDescending(): Boolean = sneaking
		override fun isAbove(shape: VoxelShape, pos: BlockPos, defaultValue: Boolean): Boolean =
			y > pos.y + shape.max(Direction.Axis.Y) - 1.0E-5
		override fun isHoldingItem(item: Item): Boolean = false
		override fun alwaysCollideWithFluid(): Boolean = false
		override fun canStandOnFluid(above: FluidState, fluid: FluidState): Boolean = false
		override fun getCollisionShape(state: BlockState, getter: CollisionGetter, pos: BlockPos): VoxelShape = state.getCollisionShape(getter, pos, this)
	}

	private fun box(px: Double = x, py: Double = y, pz: Double = z, tall: Double = height) = AABB(px - HALF, py, pz - HALF, px + HALF, py + tall, pz + HALF)

	/** One client tick with these keys: vanilla's order of jump, push, move, friction and the effects of the blocks touched. */
	fun tick(forward: Int, strafe: Int, jump: Boolean, sprint: Boolean, sneak: Boolean) {
		if (abs(vx) < TINY) vx = 0.0
		if (abs(vy) < TINY) vy = 0.0
		if (abs(vz) < TINY) vz = 0.0
		// The crouch follows the key a tick later: the first tick of a sneak pushes at full speed, the first one after it still slowly.
		height = if ((sneaking || !free(box(tall = STANDING))) && free(box(tall = CROUCHING))) CROUCHING else STANDING
		sneaking = sneak
		sprinting = forward > 0 && !sneak && (sprint || sprinting) && !(sprinting && pushes)
		if (jumpDelay > 0) jumpDelay--
		if (!jump) jumpDelay = 0
		if (jump && onGround && jumpDelay == 0) {
			vy = maxOf(vy, jumpStrength * jumpFactor() + 0.1 * jumpBoost)
			if (sprinting) {
				val push = TravelKeys.keyPush(yaw, 1, 0, 0.2)
				vx += push[0]
				vz += push[1]
			}
			jumpDelay = JUMP_DELAY
		}
		val ground = if (onGround) friction else 1.0
		val push = if (!onGround) (if (sprinting) 0.026 else 0.02) else if (ground > 0.6) speed * (0.21600002 / (ground * ground * ground)) else speed
		val keys = TravelKeys.keyPush(yaw, forward, strafe, push * TravelKeys.keyInputScale(forward, strafe, height == CROUCHING, 0.3))
		vx += keys[0]
		vz += keys[1]
		if (climbing()) {
			vx = vx.coerceIn(-CLIMB, CLIMB)
			vz = vz.coerceIn(-CLIMB, CLIMB)
			vy = maxOf(vy, if (sneak && !inside().`is`(Blocks.SCAFFOLDING)) 0.0 else -CLIMB)
		}
		move(sneak)
		if ((pushes || jump) && climbing()) vy = CLIMB_UP
		vy = (vy - gravity) * 0.98
		vx *= ground * 0.91
		vz *= ground * 0.91
		touch()
	}

	private fun move(sneak: Boolean) {
		var dx = vx
		var dy = vy
		var dz = vz
		if (stuckX > 0.0) {
			dx *= stuckX
			dy *= stuckY
			dz *= stuckX
			stuckX = 0.0
			vx = 0.0
			vy = 0.0
			vz = 0.0
		}
		if (sneak && dy <= 0.0 && onGround) {
			while (dx != 0.0 && falls(dx, 0.0)) dx = shorter(dx)
			while (dz != 0.0 && falls(0.0, dz)) dz = shorter(dz)
			while (dx != 0.0 && dz != 0.0 && falls(dx, dz)) {
				dx = shorter(dx)
				dz = shorter(dz)
			}
		}
		val moved = collide(dx, dy, dz)
		x += moved[0]
		y += moved[1]
		z += moved[2]
		val hitX = abs(dx - moved[0]) > EPSILON
		val hitZ = abs(dz - moved[2]) > EPSILON
		pushes = hitX || hitZ
		val hitY = dy != moved[1]
		onGround = hitY && dy < 0.0
		if (hitX) vx = 0.0
		if (hitZ) vz = 0.0
		if (hitY) {
			val bounce = if (onGround && -vy > gravity && !sneak) at(x, y - 0.2, z).block.bounceRestitution.toDouble() else 0.0
			vy = -vy * bounce
		}
		val factor = inside().block.speedFactor.let { if (it == 1.0f) below().block.speedFactor else it }.toDouble()
		vx *= factor
		vz *= factor
	}

	private fun shorter(value: Double): Double = if (abs(value) <= 0.05) 0.0 else value - 0.05 * sign(value)

	/** A move of ([dx], [dz]) leaves nothing within a step below the feet. */
	private fun falls(dx: Double, dz: Double): Boolean =
		free(AABB(x - HALF + SKIN + dx, y - stepHeight - SKIN, z - HALF + SKIN + dz, x + HALF - SKIN + dx, y, z + HALF - SKIN + dz))

	/** Vanilla's `Entity.collide`: the move until something stops it, or over a step when that gets further. */
	private fun collide(dx: Double, dy: Double, dz: Double): DoubleArray {
		val body = box()
		val plain = along(body, dx, dy, dz, shapes(body.expandTowards(dx, dy, dz)))
		val lands = dy != plain[1] && dy < 0.0
		if (stepHeight <= 0.0 || !(lands || onGround) || dx == plain[0] && dz == plain[2]) return plain
		val grounded = if (lands) body.move(0.0, plain[1], 0.0) else body
		var area = grounded.expandTowards(dx, stepHeight, dz)
		if (!lands) area = area.expandTowards(0.0, -1.0E-5, 0.0)
		val shapes = shapes(area)
		val rises = sortedSetOf<Float>()
		for (solid in shapes) for (coordinate in solid.shape.getCoords(Direction.Axis.Y)) {
			val rise = (coordinate + solid.y - grounded.minY).toFloat()
			if (rise >= 0.0f && rise != plain[1].toFloat() && rise <= stepHeight.toFloat()) rises += rise
		}
		for (rise in rises) {
			val stepped = along(grounded, dx, rise.toDouble(), dz, shapes)
			if (stepped[0] * stepped[0] + stepped[2] * stepped[2] > plain[0] * plain[0] + plain[2] * plain[2]) {
				stepped[1] -= body.minY - grounded.minY
				return stepped
			}
		}
		return plain
	}

	private fun along(body: AABB, dx: Double, dy: Double, dz: Double, shapes: List<Solid>): DoubleArray {
		val moved = doubleArrayOf(0.0, 0.0, 0.0)
		fun axis(axis: Direction.Axis, index: Int, distance: Double) {
			if (distance == 0.0) return
			var left = distance
			for (solid in shapes) {
				if (abs(left) < SKIN) {
					left = 0.0
					break
				}
				left = solid.shape.collide(axis, body.move(moved[0] - solid.x, moved[1] - solid.y, moved[2] - solid.z), left)
			}
			moved[index] = left
		}
		axis(Direction.Axis.Y, 1, dy)
		if (abs(dx) < abs(dz)) {
			axis(Direction.Axis.Z, 2, dz)
			axis(Direction.Axis.X, 0, dx)
		} else {
			axis(Direction.Axis.X, 0, dx)
			axis(Direction.Axis.Z, 2, dz)
		}
		return moved
	}

	/** The collision shapes in the cells [area] reaches, one lower for the tall ones (fences, walls). */
	private fun shapes(area: AABB): List<Solid> {
		val found = ArrayList<Solid>()
		each(area, 1) { state, cx, cy, cz ->
			val shape = state.getCollisionShape(world, pos.set(cx, cy, cz), context)
			if (!shape.isEmpty) found += Solid(shape, cx, cy, cz)
		}
		return found
	}

	/** The collision shape of the block at a cell. */
	private class Solid(val shape: VoxelShape, val x: Int, val y: Int, val z: Int) {
		fun meets(area: AABB): Boolean = shape.meets(area, x, y, z)
	}

	fun free(area: AABB): Boolean {
		val inner = area.deflate(SKIN)
		return shapes(area).none { it.meets(inner) }
	}

	/** The body stands on something at its place, within [depth] below the feet. */
	fun held(depth: Double): Boolean = !free(AABB(x - HALF, y - depth, z - HALF, x + HALF, y, z + HALF))

	/** The body fits here standing up. */
	fun fits(): Boolean = free(box(tall = STANDING))

	private inline fun each(area: AABB, deeper: Int, action: (BlockState, Int, Int, Int) -> Unit) {
		for (cx in floor(area.minX - SKIN).toInt()..floor(area.maxX + SKIN).toInt()) {
			for (cy in floor(area.minY - SKIN).toInt() - deeper..floor(area.maxY + SKIN).toInt()) {
				for (cz in floor(area.minZ - SKIN).toInt()..floor(area.maxZ + SKIN).toInt()) {
					val state = world.state(cx, cy, cz)
					if (!state.isAir) action(state, cx, cy, cz)
				}
			}
		}
	}

	/** What the blocks the body stands on and in do to it, for the next tick's move. */
	private fun touch() {
		hurt = false
		left = false
		wet = false
		if (onGround) {
			val ground = at(x, y - 0.2, z)
			val effects = BlockEffects.of(ground)
			if (effects.hurtsOn) {
				hurt = true
				touched = ground
			}
			if (effects.slowsOn && abs(vy) < 0.1 && !sneaking) {
				val scale = 0.4 + abs(vy) * 0.2
				vx *= scale
				vz *= scale
			}
		}
		val body = box().deflate(1.0E-5)
		each(body, 0) { state, cx, cy, cz ->
			if (!body.intersects(cx.toDouble(), cy.toDouble(), cz.toDouble(), cx + 1.0, cy + 1.0, cz + 1.0)) return@each
			val fluid = state.fluidState
			if (!fluid.isEmpty && cy + fluid.getHeight(world, pos.set(cx, cy, cz)) > y) wet = true
			val effects = BlockEffects.of(state)
			if (effects.isPlain) return@each
			if (effects.shape != null && !effects.shape.meets(body, cx, cy, cz)) return@each
			if (effects.hurtsIn) hurt = true
			if (effects.leaves) left = true
			if (effects.stuckX > 0.0 && (!effects.feetOnly || inside() === state)) {
				stuckX = effects.stuckX
				stuckY = effects.stuckY
			}
			touched = state
		}
	}

	private fun climbing(): Boolean {
		val state = inside()
		if (state.`is`(BlockTags.CLIMBABLE)) return true
		if (state.block !is TrapDoorBlock || !state.getValue(TrapDoorBlock.OPEN)) return false
		val under = at(x, y - 1.0, z)
		return under.`is`(Blocks.LADDER) && under.getValue(LadderBlock.FACING) == state.getValue(TrapDoorBlock.FACING)
	}

	private fun jumpFactor(): Double = inside().block.jumpFactor.let { if (it == 1.0f) below().block.jumpFactor else it }.toDouble()

	private fun at(px: Double, py: Double, pz: Double): BlockState = world.state(floor(px).toInt(), floor(py).toInt(), floor(pz).toInt())

	private fun inside(): BlockState = at(x, y, z)

	/** The block vanilla takes friction and speed from (`getBlockPosBelowThatAffectsMyMovement`): of the ones that hold the body the nearest to its middle, half a block down. */
	private fun below(): BlockState {
		val cy = floor(y - 0.500001).toInt()
		var best = Double.MAX_VALUE
		var found: BlockState? = null
		val feet = AABB(x - HALF, y - 1.0E-6, z - HALF, x + HALF, y, z + HALF)
		each(feet, 1) { state, cx, by, cz ->
			val distance = (cx + 0.5 - x) * (cx + 0.5 - x) + (by + 0.5 - y) * (by + 0.5 - y) + (cz + 0.5 - z) * (cz + 0.5 - z)
			if (distance < best) {
				val shape = state.getCollisionShape(world, pos.set(cx, by, cz), context)
				if (shape.meets(feet, cx, by, cz)) {
					best = distance
					val whole = state.`is`(BlockTags.WALLS) || state.block is FenceGateBlock
					found = if (whole) state else world.state(cx, cy, cz)
				}
			}
		}
		return found ?: world.state(floor(x).toInt(), cy, floor(z).toInt())
	}

	companion object {
		const val HALF = 0.3
		const val STANDING = 1.8
		private const val CROUCHING = 1.5
		private const val SKIN = 1.0E-7
		private const val EPSILON = 1.0E-5
		private const val TINY = 0.003
		private const val CLIMB = 0.15
		private const val CLIMB_UP = 0.2
		private const val JUMP_DELAY = 10
	}
}

/** Some box of this shape, in the cell ([x], [y], [z]), overlaps [area]. */
private fun VoxelShape.meets(area: AABB, x: Int, y: Int, z: Int): Boolean {
	if (this === Shapes.block()) return area.intersects(x.toDouble(), y.toDouble(), z.toDouble(), x + 1.0, y + 1.0, z + 1.0)
	var meets = false
	forAllBoxes { x0, y0, z0, x1, y1, z1 -> meets = meets || area.intersects(x + x0, y + y0, z + z0, x + x1, y + y1, z + z1) }
	return meets
}
