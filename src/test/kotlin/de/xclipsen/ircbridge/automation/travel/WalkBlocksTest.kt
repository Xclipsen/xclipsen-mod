package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.server.Bootstrap
import net.minecraft.tags.BlockTags
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FenceGateBlock
import net.minecraft.world.level.block.LadderBlock
import net.minecraft.world.level.block.ScaffoldingBlock
import net.minecraft.world.level.block.TrapDoorBlock
import net.minecraft.world.level.block.state.BlockState
import java.nio.file.Files
import java.nio.file.Path
import java.util.EnumMap
import java.util.TreeMap
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals

class WalkBlocksTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	enum class Kind { STUCK, FALLS, HIDDEN, LOST, HEIGHT, JUMPS, AVOIDS, HURTS, HARMLESS, LEAVES, WET, SLOW, BOUNCES, EDGE_BLIND, EDGE_SHY }

	private val stone = Blocks.STONE.defaultBlockState()
	private val steps = doubleArrayOf(0.6, 1.2)
	private val out = LongArray(1)

	private fun groups(): Map<String, List<BlockState>> = Block.BLOCK_STATE_REGISTRY.filter { !it.isAir }.groupBy(::signature)

	private fun signature(state: BlockState): String {
		val info = WarpBlocks.info(state)
		val effects = BlockEffects.of(state)
		val block = state.block
		return buildString {
			append(info.flags).append(info.boxes.contentToString())
			append(BlockEffects.shapeOf(state).toAabbs())
			append(System.identityHashCode(effects).takeIf { effects.shape != null || !effects.isPlain || effects.hurtsOn || effects.slowsOn })
			append(block.friction).append(block.speedFactor).append(block.jumpFactor).append(block.bounceRestitution)
			append(state.`is`(BlockTags.CLIMBABLE)).append(state.`is`(BlockTags.FENCES)).append(state.`is`(BlockTags.WALLS)).append(block is FenceGateBlock)
			append(state.fluidState.type).append(state.fluidState.ownHeight)
			if (state.hasOffsetFunction() || block is ScaffoldingBlock) append(state)
			if (block is LadderBlock || block is TrapDoorBlock) append(block is LadderBlock)
		}
	}

	private fun floor(): BlockWorld = BlockWorld().box(-2, 99, -2, 16, 99, 2, stone)

	fun audit(state: BlockState): Map<Kind, String> {
		val found = EnumMap<Kind, String>(Kind::class.java)
		fun found(kind: Kind, text: String) { found.putIfAbsent(kind, text) }
		val info = WarpBlocks.info(state)
		val effects = BlockEffects.of(state)
		val harm = effects.hurtsIn || effects.hurtsOn || effects.stuckX > 0.0
		val believedHarm = info.flags and WarpBlocks.HARMFUL != 0
		if (harm && !believedHarm) found(Kind.HURTS, "hurts or traps")
		if (believedHarm && !harm) found(Kind.HARMLESS, "does nothing")
		if (effects.leaves && !believedHarm) found(Kind.LEAVES, "takes the player away")
		stands(state, "on the ground", BlockWorld().box(2, 99, -1, 4, 99, 1, stone).set(3, 100, 0, state), 100, ::found)
		stands(state, "over a hole", BlockWorld().set(3, 100, 0, state), 100, ::found)
		for (step in steps) {
			crosses("at the feet, step $step", floor().set(3, 100, 0, state), step, ::found)
			crosses("at the head, step $step", floor().set(3, 101, 0, state), step, ::found)
		}
		slows("in it", floor().box(3, 100, 0, 14, 100, 0, state), ::found)
		slows("on it", floor().box(3, 99, 0, 14, 99, 0, state), ::found)
		edges(BlockWorld().set(0, 99, 0, state), 99.0 + info.top, ::found)
		return found
	}

	/** Dropped onto the middle of the cell: where the body comes to rest, and what the walker says of that column. */
	private fun stands(state: BlockState, where: String, world: BlockWorld, y: Int, found: (Kind, String) -> Unit) {
		val body = BlockBody(world, 3.5, y + 2.0, 0.5, 0.1)
		var still = 0
		var lowest = body.y
		var bounce = 0.0
		var ticks = 0
		while (ticks++ < 900 && still < 5 && body.y > y - 4) {
			val before = body.y
			body.tick(0, 0, false, false, false)
			lowest = minOf(lowest, body.y)
			bounce = maxOf(bounce, body.y - lowest)
			still = if (body.onGround && body.y == before) still + 1 else 0
		}
		if (bounce > 0.3) found(Kind.BOUNCES, fmt(bounce) + " up after 2 blocks")
		val rest = if (still >= 5) body.y else Double.NaN
		val believed = (y - 1..y + 2).filter { WalkCells.standable(world.cells, 3, it, 0) }.map { WalkCells.feetY(world.cells, 3, it, 0) }
		if (rest.isNaN()) {
			if (believed.isNotEmpty()) found(Kind.FALLS, "$where: stands at ${fmt(believed.first() - y)}, falls through")
			return
		}
		if (believed.any { abs(it - rest) <= SAME_HEIGHT }) {
			if (body.wet) found(Kind.WET, "$where: in water at ${fmt(rest - y)}")
			return
		}
		if (believed.any { it > rest }) found(Kind.FALLS, "$where: stands at ${fmt(believed.max() - y)}, rests at ${fmt(rest - y)}")
		if (believed.any { it < rest }) found(Kind.HEIGHT, "$where: stands at ${fmt(believed.min() - y)}, rests at ${fmt(rest - y)}")
		if (body.hurt || body.left || body.wet) return
		if (believed.isEmpty()) found(Kind.HIDDEN, "$where: rests at ${fmt(rest - y)}")
		if (WalkCells.standingCell(world.cells, body.x, body.y, body.z) == null) found(Kind.LOST, "$where: no cell at ${fmt(rest - y)}")
	}

	/** Runs along x into the cell at x 3, with what the walker plans there. */
	private fun crosses(where: String, world: BlockWorld, step: Double, found: (Kind, String) -> Unit) {
		val kind = WalkCells.move(world.cells, 2, 100, 0, 0, out, WalkPhysics(stepHeight = step))
		val walked = run(world, step, jump = false)
		if (walked.touchedHarm) return
		if (kind == WalkCells.NONE) {
			if (walked.passed) found(Kind.AVOIDS, "$where: walks past at ${fmt(walked.height - 100)}")
			return
		}
		val height = WalkCells.feetY(world.cells, out[0])
		val fine = walked.passed && abs(walked.height - height) <= SAME_HEIGHT
		if (kind == WalkCells.WALK) {
			if (!walked.passed) found(Kind.STUCK, "$where: walk to ${fmt(height - 100)}, stops at x ${fmt(walked.x)}")
			else if (!fine) found(Kind.HEIGHT, "$where: walk at ${fmt(height - 100)}, is at ${fmt(walked.height - 100)}")
		} else if (kind == WalkCells.JUMP) {
			if (fine) found(Kind.JUMPS, "$where: jump to ${fmt(height - 100)}, walks up")
			else if (!run(world, step, jump = true).passed) found(Kind.STUCK, "$where: jump to ${fmt(height - 100)}, stops")
		}
	}

	private class Run(val passed: Boolean, val height: Double, val x: Double, val touchedHarm: Boolean)

	private fun run(world: BlockWorld, step: Double, jump: Boolean): Run {
		val body = BlockBody(world, 0.5, 100.0, 0.5, SPEED, step)
		body.yaw = EAST
		var height = Double.NaN
		var harm = false
		repeat(120) {
			val before = body.y
			val at = body.x
			body.tick(1, 0, jump && body.x > 3.5 - WalkFollower.JUMP_DISTANCE && body.x < 3.5, true, false)
			harm = harm || body.hurt || body.left || body.wet
			// Feet over the middle of the cell, between two ticks.
			if (height.isNaN() && body.x >= 3.5) height = if (body.onGround) body.y else maxOf(before, body.y).also { at.hashCode() }
			if (body.x > 4.9) return Run(true, height, body.x, harm)
		}
		return Run(false, height, body.x, harm)
	}

	/** A row of the block along the way: the speed over its last cells against bare stone. */
	private fun slows(where: String, world: BlockWorld, found: (Kind, String) -> Unit) {
		val speed = speed(world)
		if (!speed.isNaN() && speed < SLOW_SHARE * plainSpeed) found(Kind.SLOW, "$where: ${fmt(speed)} instead of ${fmt(plainSpeed)} blocks a tick")
	}

	private val plainSpeed by lazy { speed(floor()) }

	private fun speed(world: BlockWorld): Double {
		val body = BlockBody(world, 0.5, 100.0, 0.5, SPEED, 1.2)
		body.yaw = EAST
		var from = 0
		var fromX = 0.0
		var height = Double.NaN
		for (tick in 1..900) {
			body.tick(1, 0, false, true, false)
			if (body.x < 7.0) continue
			if (from == 0) {
				from = tick
				fromX = body.x
				height = body.y
			}
			if (abs(body.y - height) > 0.05) return Double.NaN
			if (body.x > 12.0) return (body.x - fromX) / (tick - from)
		}
		return if (from == 0) Double.NaN else (body.x - fromX) / (900 - from)
	}

	/** The block alone in the air, the body on top of it at places over and beside it: held or not. */
	private fun edges(world: BlockWorld, y: Double, found: (Kind, String) -> Unit) {
		for (px in EDGE_PLACES) for (pz in EDGE_PLACES) {
			val body = BlockBody(world, px, y, pz, SPEED)
			if (!body.fits()) continue
			val held = body.held(WalkPhysics.VANILLA_STEP_HEIGHT)
			val believed = WalkEdges.supported(world.cells, px, y, pz)
			if (believed && !held) found(Kind.EDGE_BLIND, "at ${fmt(px)},${fmt(pz)} of its cell")
			if (held && !believed) found(Kind.EDGE_SHY, "at ${fmt(px)},${fmt(pz)} of its cell")
		}
	}

	@Test
	fun `every block class that does something to a body is known`() {
		val found = BuiltInRegistries.BLOCK.flatMap { BlockEffects.overriders(it) }.toSortedSet()
		assertEquals(BlockEffects.RULES.keys.toSortedSet(), found)
	}

	@Test
	fun `what the walker believes of a block is what a body does there`() {
		val lines = TreeMap<String, Int>()
		val rows = ArrayList<String>()
		val groups = groups()
		for (states in groups.values) {
			val found = audit(states.first())
			for (state in states) {
				rows += row(state, found)
				for ((kind, text) in found) lines.merge("$kind ${state.block.javaClass.simpleName} $text", 1, Int::plus)
			}
		}
		println("${groups.size} groups")
		System.getenv("XCLIPSEN_BLOCK_AUDIT")?.let { Files.write(Path.of(it), rows.sorted()) }
		for ((line, count) in lines) println("$count\t$line")
	}

	private fun row(state: BlockState, found: Map<Kind, String>): String {
		val id = BuiltInRegistries.BLOCK.getKey(state.block).toString()
		val properties = state.properties.joinToString(",") { it.name + "=" + name(state, it) }
		return "$id[$properties]\t${WarpBlocks.flags(state)}\t${WarpBlocks.info(state).boxes.joinToString(",")}\t${state.block.javaClass.simpleName}\t" +
			found.entries.joinToString("|") { "${it.key}:${it.value}" }
	}

	private fun <T : Comparable<T>> name(state: BlockState, property: net.minecraft.world.level.block.state.properties.Property<T>): String = property.getName(state.getValue(property))

	private fun fmt(value: Double): String = String.format(java.util.Locale.ROOT, "%.2f", value)

	private companion object {
		const val EAST = -90.0f
		/** The player's usual speed: 400. */
		const val SPEED = 0.4
		const val SAME_HEIGHT = 0.11
		const val SLOW_SHARE = 0.75
		val EDGE_PLACES = doubleArrayOf(-0.25, -0.1, 0.1, 0.3, 0.5, 0.7, 0.9, 1.1, 1.25)
	}
}
