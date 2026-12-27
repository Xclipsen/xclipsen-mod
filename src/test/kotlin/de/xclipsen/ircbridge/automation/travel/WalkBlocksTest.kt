package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.tags.BlockTags
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FenceGateBlock
import net.minecraft.world.level.block.LadderBlock
import net.minecraft.world.level.block.ScaffoldingBlock
import net.minecraft.world.level.block.SnowLayerBlock
import net.minecraft.world.level.block.TrapDoorBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.Property
import java.nio.file.Files
import java.nio.file.Path
import java.util.TreeMap
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every block state of the game: what [WalkCells], [WarpBlocks] and [WalkEdges] say of it against what a [BlockBody] does on
 * its real shape. The states come from the registry, so a new game version's blocks are looked at too.
 * With `XCLIPSEN_BLOCK_AUDIT=<file>` the findings of every state are written there, one line each.
 */
class WalkBlocksTest {
	init {
		BlockWorld.boot()
	}

	private enum class Kind {
		/** The walker plans to walk or jump there, the body does not get through. */
		STUCK,
		/** The walker stands on it, the body sinks in or falls through. */
		FALLS,
		/** The body rests there, the walker finds no cell under it and cannot plan. */
		LOST,
		/** The body goes over it at another height than planned. */
		HEIGHT,
		/** The walker jumps where the body walks up. */
		JUMPS,
		/** The walker plans around it, the body walks past or through. */
		AVOIDS,
		/** The walker goes in, it hurts or holds the body. */
		HURTS,
		/** The walker plans around it, it does nothing. */
		HARMLESS,
		/** The walker goes in, it takes the player to another place. */
		LEAVES,
		/** The walker counts it as a dry floor, the feet are in water. */
		WET,
		/** The walker counts it as fast as any floor, it takes at least a third longer. */
		SLOW,
		/** The walker lands on it, the body jumps up again. */
		BOUNCES,
		/** The walker believes the body is held beside its shape. */
		EDGE_BLIND,
		/** The walker believes it does not hold the body, it does. */
		EDGE_SHY,
	}

	private val stone = Blocks.STONE.defaultBlockState()
	private val steps = doubleArrayOf(0.6, 1.2)
	private val out = LongArray(1)

	private fun groups(): Map<String, List<BlockState>> = Block.BLOCK_STATE_REGISTRY.filter { !it.isAir }.groupBy(::signature)

	private fun signature(state: BlockState): String {
		val info = BlockWorld.info(state)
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

	/** What the walker gets wrong about this block, by kind and place. */
	private fun audit(state: BlockState): Map<String, String> {
		val found = TreeMap<String, String>()
		fun found(kind: Kind, where: String, text: String) { found.putIfAbsent("$kind $where".trim(), text) }
		val info = BlockWorld.info(state)
		val effects = BlockEffects.of(state)
		val harm = effects.hurtsIn || effects.hurtsOn || effects.stuckX > 0.0
		val believedHarm = info.flags and WarpBlocks.HARMFUL != 0
		if (harm && !believedHarm) found(Kind.HURTS, "", "hurts or traps")
		if (believedHarm && !harm) found(Kind.HARMLESS, "", "does nothing")
		if (effects.leaves && !believedHarm) found(Kind.LEAVES, "", "takes the player away")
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
	private fun stands(state: BlockState, where: String, world: BlockWorld, y: Int, found: (Kind, String, String) -> Unit) {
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
		if (bounce > 0.3) found(Kind.BOUNCES, "", fmt(bounce) + " up after 2 blocks")
		val rest = if (still >= 5) body.y else Double.NaN
		val believed = (y - 1..y + 2).filter { WalkCells.standable(world.cells, 3, it, 0) }.map { WalkCells.feetY(world.cells, 3, it, 0) }
		if (rest.isNaN()) {
			if (believed.isNotEmpty()) found(Kind.FALLS, where, "stands at ${fmt(believed.first() - y)}, falls through")
			return
		}
		if (believed.any { abs(it - rest) <= SAME_HEIGHT }) {
			if (body.wet) found(Kind.WET, where, "in water at ${fmt(rest - y)}")
			return
		}
		if (believed.any { it > rest }) found(Kind.FALLS, where, "stands at ${fmt(believed.max() - y)}, rests at ${fmt(rest - y)}")
		if (believed.any { it < rest }) found(Kind.HEIGHT, where, "stands at ${fmt(believed.min() - y)}, rests at ${fmt(rest - y)}")
		if (body.hurt || body.left || body.wet) return
		if (WalkCells.standingCell(world.cells, body.x, body.y, body.z) == null) found(Kind.LOST, where, "rests at ${fmt(rest - y)}, no cell there")
	}

	/** Runs along x into the cell at x 3, with what the walker plans there. */
	private fun crosses(where: String, world: BlockWorld, step: Double, found: (Kind, String, String) -> Unit) {
		val kind = WalkCells.move(world.cells, 2, 100, 0, 0, out, WalkPhysics(stepHeight = step))
		val walked = run(world, step, jump = false)
		if (walked.touchedHarm) return
		if (kind == WalkCells.NONE) {
			if (walked.passed) found(Kind.AVOIDS, where, "walks past at ${fmt(walked.height - 100)}")
			return
		}
		val height = WalkCells.feetY(world.cells, out[0])
		val fine = walked.passed && abs(walked.height - height) <= SAME_HEIGHT
		if (kind == WalkCells.WALK) {
			if (!walked.passed) found(Kind.STUCK, where, "walk to ${fmt(height - 100)}, stops at x ${fmt(walked.x)}")
			else if (!fine) found(Kind.HEIGHT, where, "walk at ${fmt(height - 100)}, is at ${fmt(walked.height - 100)}")
		} else if (kind == WalkCells.JUMP) {
			if (fine) found(Kind.JUMPS, where, "jump to ${fmt(height - 100)}, walks up")
			else if (!run(world, step, jump = true).passed) found(Kind.STUCK, where, "jump to ${fmt(height - 100)}, stops")
		}
	}

	private class Run(val passed: Boolean, val height: Double, val x: Double, val touchedHarm: Boolean)

	private fun run(world: BlockWorld, step: Double, jump: Boolean): Run {
		val body = BlockBody(world, 0.5, 100.0, 0.5, SPEED, step)
		body.yaw = EAST
		var height = Double.NaN
		var harm = false
		var far = body.x
		var idle = 0
		while (idle < IDLE_TICKS) {
			val before = body.y
			body.tick(1, 0, jump && body.x > 3.5 - WalkFollower.JUMP_DISTANCE && body.x < 3.5, true, false)
			harm = harm || body.hurt || body.left || body.wet
			// Feet over the middle of the cell, between two ticks.
			if (height.isNaN() && body.x >= 3.5) height = if (body.onGround) body.y else maxOf(before, body.y)
			if (body.x > 4.9) return Run(true, height, body.x, harm)
			idle = if (body.x > far + 0.01) 0 else idle + 1
			far = maxOf(far, body.x)
		}
		return Run(false, height, body.x, harm)
	}

	/** A row of the block along the way: the speed over its last cells against bare stone. */
	private fun slows(where: String, world: BlockWorld, found: (Kind, String, String) -> Unit) {
		val speed = speed(world)
		if (!speed.isNaN() && speed < SLOW_SHARE * plainSpeed) found(Kind.SLOW, where, "${fmt(speed)} instead of ${fmt(plainSpeed)} blocks a tick")
	}

	private val plainSpeed by lazy { speed(floor()) }

	/** NaN: the body does not get along the row at one height, or it goes through water or lava (the walker takes neither for a floor). */
	private fun speed(world: BlockWorld): Double {
		val body = BlockBody(world, 0.5, 100.0, 0.5, SPEED, 1.2)
		body.yaw = EAST
		var ticks = 0
		var from = 0.0
		var height = Double.NaN
		var far = body.x
		var idle = 0
		while (body.x <= 12.0) {
			body.tick(1, 0, false, true, false)
			idle = if (body.x > far + 0.01) 0 else idle + 1
			far = maxOf(far, body.x)
			if (idle > IDLE_TICKS || body.wet || body.lavaHeight > 0.0) return Double.NaN
			if (body.x < 7.0) continue
			if (height.isNaN()) {
				from = body.x
				height = body.y
			} else ticks++
			if (abs(body.y - height) > 0.05) return Double.NaN
		}
		return (body.x - from) / ticks
	}

	/** The block alone in the air, the body on top of it at places over and beside it: held or not. */
	private fun edges(world: BlockWorld, y: Double, found: (Kind, String, String) -> Unit) {
		for (px in EDGE_PLACES) for (pz in EDGE_PLACES) {
			val body = BlockBody(world, px, y, pz, SPEED)
			if (!body.fits()) continue
			val held = body.held(WalkPhysics.VANILLA_STEP_HEIGHT)
			val believed = WalkEdges.supported(world.cells, px, y, pz)
			if (believed && !held) found(Kind.EDGE_BLIND, "", "at ${fmt(px)},${fmt(pz)} of its cell")
			if (held && !believed) found(Kind.EDGE_SHY, "", "at ${fmt(px)},${fmt(pz)} of its cell")
		}
	}

	@Test
	fun `the test body burns in what it only comes through, too`() {
		BlockWorld.boot()
		val world = BlockWorld().box(-2, 99, -2, 2, 99, 4, stone).set(0, 100, 0, Blocks.FIRE.defaultBlockState())
		// It comes down beside its edge before it goes across: from 1.1 into the fire and out again in the same tick.
		for ((z, burns) in listOf(1.1 to true, 1.4 to false)) {
			val body = BlockBody(world, 0.5, 101.2, z, 0.4)
			body.vy = -0.38
			body.vz = 0.45
			body.tick()
			assertTrue(body.y < 101.0 && body.z > 1.3, "at ${body.y} ${body.z}")
			assertEquals(burns, body.hurt, "from $z")
		}
	}

	@Test
	fun `every block class that does something to a body is known`() {
		val found = BuiltInRegistries.BLOCK.flatMap { BlockEffects.overriders(it) }.toSortedSet()
		assertEquals(BlockEffects.RULES.keys.toSortedSet(), found)
	}

	@Test
	fun `the blocks of the small test grid are the game's`() {
		val blocks = listOf(
			WalkGrid.AIR to Blocks.AIR.defaultBlockState(), WalkGrid.STONE to stone, WalkGrid.SLAB to Blocks.STONE_SLAB.defaultBlockState(),
			WalkGrid.SNOW_4 to Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 4),
			WalkGrid.LAVA to Blocks.LAVA.defaultBlockState(), WalkGrid.WATER to Blocks.WATER.defaultBlockState(),
			WalkGrid.ICE to Blocks.PACKED_ICE.defaultBlockState(),
		)
		for ((ours, state) in blocks) {
			val real = BlockWorld.info(state)
			assertEquals(real.flags, ours.flags, "flags of $state")
			assertEquals(real.aotv, ours.aotv, "transmission flags of $state")
			assertEquals(real.boxes.toList(), ours.boxes.toList(), "boxes of $state")
			assertEquals(real.fluidHeight, ours.fluidHeight, "liquid in $state")
			assertEquals(real.friction, ours.friction, 1.0E-6, "friction of $state")
		}
	}

	@Test
	fun `the walker is wrong about no other block than the known ones`() {
		val found = TreeMap<String, TreeMap<String, String>>()
		val rows = ArrayList<String>()
		for (states in groups().values) {
			val wrong = audit(states.first())
			for ((what, text) in wrong) for (state in states) found.getOrPut(what) { TreeMap() }.putIfAbsent(name(state), "$text (${state.block})")
			states.mapTo(rows) { row(it, wrong) }
		}
		System.getenv("XCLIPSEN_BLOCK_AUDIT")?.let { Files.write(Path.of(it), rows.sorted()) }
		val known = KNOWN.mapValues { it.value.split(' ').toSet() }
		val worse = found.flatMap { (what, blocks) -> blocks.filterKeys { it !in known[what].orEmpty() }.map { "$what: ${it.key} ${it.value}" } }
		val better = known.flatMap { (what, blocks) -> (blocks - found[what]?.keys.orEmpty()).map { "$what: $it" } }
		assertEquals(emptyList(), worse, "The walker is wrong about more blocks than before")
		assertEquals(emptyList(), better, "The walker is right about these now, take them out of KNOWN")
	}

	private fun name(state: BlockState): String = state.block.javaClass.simpleName.removeSuffix("Block")

	private fun row(state: BlockState, found: Map<String, String>): String {
		val id = BuiltInRegistries.BLOCK.getKey(state.block).toString()
		val properties = state.properties.joinToString(",") { it.name + "=" + value(state, it) }
		return "$id[$properties]\t${BlockWorld.info(state).flags}\t${BlockWorld.info(state).boxes.joinToString(",")}\t${state.block.javaClass.simpleName}\t" +
			found.entries.joinToString("|") { "${it.key}:${it.value}" } + "\t" + if (state === state.block.defaultBlockState()) "default" else ""
	}

	private fun <T : Comparable<T>> value(state: BlockState, property: Property<T>): String = property.getName(state.getValue(property))

	private fun fmt(value: Double): String = String.format(java.util.Locale.ROOT, "%.2f", value)

	private companion object {
		const val EAST = -90.0f
		/** The player's usual speed: 400. */
		const val SPEED = 0.4
		const val SAME_HEIGHT = 0.11
		/** So long without getting further is stuck; climbing over something takes less. */
		const val IDLE_TICKS = 30
		const val SLOW_SHARE = 0.75
		/** A body's middle over and beside a cell; at the outer ones it still overlaps the cell by 0.2. */
		val EDGE_PLACES = doubleArrayOf(-0.1, 0.1, 0.3, 0.5, 0.7, 0.9, 1.1)

		/**
		 * What the walker is known to get wrong, by kind and place, as block classes. This list may only get shorter: whoever teaches the
		 * walker a block takes it out here, and nothing goes in to make a change pass. One kind of move is allowed: from a mistake that
		 * costs a fall or harm (FALLS, HURTS) to one that only costs a detour (LOST, AVOIDS), as open trapdoors, doors and ladders did.
		 */
		val KNOWN = mapOf(
			"STUCK at the head, step 0.6" to "AmethystCluster Carpet Comparator LilyPad MossyCarpet PitcherCrop Repeater SnowLayer TrapDoor WeatheringCopperTrapDoor WoolCarpet",
			"LOST on the ground" to "AmethystCluster Cake Cauldron Composter Door Fence FenceGate Ladder LayeredCauldron PistonHead SweetBerryBush TrapDoor Wall " +
				"WeatheringCopperDoor WeatheringCopperTrapDoor Web",
			"LOST over a hole" to "AmethystCluster Carpet Cauldron Comparator Composter Fence FenceGate LayeredCauldron LilyPad MossyCarpet PistonHead PitcherCrop " +
				"Repeater SnowLayer TrapDoor Wall WeatheringCopperTrapDoor WoolCarpet",
			"HEIGHT at the feet, step 1.2" to "Hopper Scaffolding",
			"HEIGHT at the head, step 1.2" to "AmethystCluster Carpet Comparator LilyPad MossyCarpet PitcherCrop Repeater SnowLayer TrapDoor WeatheringCopperTrapDoor WoolCarpet",
			"JUMPS at the feet, step 0.6" to "Bell CandleCake Lantern WeatheringLantern",
			"AVOIDS at the feet, step 0.6" to "AmethystCluster Cake Door Ladder SweetBerryBush TrapDoor WeatheringCopperDoor WeatheringCopperTrapDoor Web",
			"AVOIDS at the feet, step 1.2" to "AmethystCluster Cake Cauldron Composter Door Ladder LavaCauldron LayeredCauldron PistonHead SweetBerryBush TrapDoor " +
				"WeatheringCopperDoor WeatheringCopperTrapDoor Web",
			"AVOIDS at the head, step 0.6" to "AmethystCluster Door Ladder Scaffolding SweetBerryBush TrapDoor WallHangingSign WeatheringCopperDoor WeatheringCopperTrapDoor Web",
			"AVOIDS at the head, step 1.2" to "AmethystCluster BrewingStand Door Ladder Lectern Scaffolding SweetBerryBush TrapDoor WallHangingSign WeatheringCopperDoor WeatheringCopperTrapDoor Web",
			"LEAVES" to "EndGateway EndPortal NetherPortal",
			"WET on the ground" to "AmethystCluster BigDripleaf CalibratedSculkSensor Chain Chest Conduit CopperChest CopperGolemStatue DriedGhast EnderChest HeavyCore Lantern " +
				"LightningRod PointedDripstone SculkSensor SculkShrieker Slab SulfurSpike TrappedChest WeatheringCopperChain WeatheringCopperChest " +
				"WeatheringCopperGolemStatue WeatheringCopperSlab WeatheringLantern WeatheringLightningRod",
			"WET over a hole" to "AmethystCluster BigDripleaf CalibratedSculkSensor Chain Chest Conduit CopperChest CopperGolemStatue DriedGhast EnderChest HeavyCore Lantern " +
				"LightningRod PointedDripstone SculkSensor SculkShrieker Slab SulfurSpike TrappedChest WeatheringCopperChain WeatheringCopperChest " +
				"WeatheringCopperGolemStatue WeatheringCopperSlab WeatheringLantern WeatheringLightningRod",
			"SLOW in it" to "CaveVines CaveVinesPlant Honey Ladder PowderSnow Scaffolding Slime SoulSand SweetBerryBush TwistingVines TwistingVinesPlant Vine Web WeepingVines " +
				"WeepingVinesPlant",
			"SLOW on it" to "Honey Slime SoulSand",
			"BOUNCES" to "Bed ShelfMushroom Slime",
			"EDGE_BLIND" to "BrewingStand Lectern",
			"EDGE_SHY" to "Cactus Campfire LavaCauldron Magma",
		)
	}
}
