package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertTrue

/** Presses the keys of [LiquidSteering] on [body], tick by tick. */
internal class Swimmer(private val body: BlockBody) {
	private var lastY = body.y

	fun tick(wades: Boolean, long: Boolean, left: Double, rise: Double, lid: Boolean = false) {
		val state = LiquidSteering.State(
			maxOf(body.waterHeight, body.lavaHeight), body.eyesInWater, lid, body.y - lastY, body.onGround, body.swimming, wades, long, left, rise, body.stepHeight,
		)
		lastY = body.y
		val keys = LiquidSteering.keys(state)
		if (!keys.pitch.isNaN()) body.pitch = keys.pitch
		body.tick(forward = if (keys.forward) 1 else 0, jump = keys.jump, sprint = keys.sprint)
	}
}

/** The keys of [LiquidSteering] on a body in water and lava, for every speed, step height and Jump Boost a player may have. */
class LiquidSteeringTest {
	init {
		BlockWorld.boot()
	}

	private val stone = Blocks.STONE.defaultBlockState()
	private val water = Blocks.WATER.defaultBlockState()
	private val lava = Blocks.LAVA.defaultBlockState()

	private class Crossing(val ticks: Int, val inLiquid: Int, val highest: Double)

	private class Player(val speed: Double, val step: Double, val jumpBoost: Int) {
		override fun toString() = "Speed ${(speed * 1000).toInt()}, step $step, Jump Boost $jumpBoost"
	}

	private val players = listOf(0.1, 0.2, 0.3, 0.4, 0.5).flatMap { speed -> listOf(0.6, 1.2).flatMap { step -> listOf(0, 4).map { Player(speed, step, it) } } }

	/** From [from] in a pool [width] wide and [depth] deep onto its far shore; the [Crossing.highest] point is over the shore. */
	private fun cross(player: Player, width: Int, depth: Int, from: Double, liquid: BlockState = water, y: Double = 100.0 - depth): Crossing {
		val world = BlockWorld().box(-20, 80, -3, width + 40, 99, 3, stone).box(0, 100 - depth, -3, width - 1, 99, 3, liquid)
		val body = BlockBody(world, from, y, 0.5, player.speed, player.step, jumpBoost = player.jumpBoost).apply { yaw = -90f }
		val swimmer = Swimmer(body)
		var inLiquid = 0
		var highest = 0.0
		var arrived = 0
		for (tick in 1..600) {
			if (maxOf(body.waterHeight, body.lavaHeight) > 0.0) inLiquid = tick
			val long = liquid === water && LiquidPhysics(player.speed).swims(width.toDouble())
			swimmer.tick(wades = depth == 1, long, left = width - BlockBody.HALF - body.x, rise = depth.toDouble())
			highest = maxOf(highest, body.y - 100.0)
			if (arrived == 0 && body.x > width + 0.3 && body.onGround) arrived = tick
			if (arrived > 0 && tick > arrived + 10) return Crossing(arrived, inLiquid, highest)
		}
		throw AssertionError("$player: still at ${body.x}, ${body.y} in $width wide, $depth deep")
	}

	@Test
	fun `out of water of any depth onto the bank, with no jump on it`() {
		for (player in players) for (depth in 1..3) {
			val way = cross(player, 6, depth, 2.7)
			assertTrue(way.ticks in 10..60, "$player, $depth deep: ${way.ticks} ticks")
			assertTrue(way.highest <= 1.3, "$player, $depth deep: ${way.highest} up")
		}
	}

	@Test
	fun `deep under water it comes up first`() {
		for (player in players) {
			fun keys(lid: Boolean, climbed: Double) = LiquidSteering.keys(
				LiquidSteering.State(4.8, eyesUnder = true, lid, climbed, onGround = false, swimming = false, wades = false, long = false, left = 4.0, rise = 5.0, player.step),
			)
			assertTrue(keys(lid = false, climbed = 0.1).let { it.jump && !it.forward })
			assertTrue(keys(lid = true, climbed = 0.1).let { it.jump && it.forward })
			assertTrue(keys(lid = false, climbed = 0.0).let { it.jump && it.forward })
			assertTrue(cross(player, 6, 5, 2.7).ticks < 80, "$player")
		}
	}

	/** Ticks until a body that starts [depth] deep in the middle of a pool 12 wide has its eyes in the air, or -1. */
	private fun surfaces(depth: Int, knowsLid: Boolean, cover: BlockWorld.() -> Unit): Int {
		val world = BlockWorld().box(-9, 80, -9, 20, 99, 9, stone).box(0, 100 - depth, -6, 11, 99, 6, water).apply(cover)
		val body = BlockBody(world, 5.5, 100.0 - depth, 0.5, 0.4)
		val swimmer = Swimmer(body)
		for (tick in 1..200) {
			val way = LiquidCells.wayUp(world.cells, body.x, body.y, body.z) ?: return -1
			val to = way[minOf(1, way.size - 1)]
			body.yaw = EtherwarpRays.yawOf(BlockPos.getX(to) + 0.5 - body.x, BlockPos.getZ(to) + 0.5 - body.z)
			val lid = knowsLid && LiquidCells.lid(world.cells, floor(body.x).toInt(), floor(body.y).toInt(), floor(body.z).toInt())
			swimmer.tick(wades = false, long = false, left = 5.0, rise = depth.toDouble(), lid)
			if (body.waterHeight > 0.0 && body.waterHeight < 1.2) return tick
		}
		return -1
	}

	@Test
	fun `from under a lid it goes to the open water beside`() {
		val pad = Blocks.LILY_PAD.defaultBlockState()
		val covers = mapOf<String, BlockWorld.() -> Unit>(
			"one pad" to { set(5, 100, 0, pad) },
			"many pads" to { box(3, 100, -6, 7, 100, 6, pad) },
			"a ledge" to { box(2, 100, -6, 11, 100, 6, stone) },
			"a ledge a block down" to { box(3, 99, -6, 11, 99, 6, stone) },
		)
		for ((name, cover) in covers) for (depth in 3..5) for (knowsLid in listOf(true, false)) {
			val ticks = surfaces(depth, knowsLid, cover)
			assertTrue(ticks in 1..90, "$name, $depth deep, lid known $knowsLid: $ticks ticks")
		}
	}

	@Test
	fun `a long way is swum`() {
		for (player in players) for (depth in listOf(2, 4)) {
			val way = cross(player, 24, depth, 0.5, y = 98.6)
			assertTrue(way.ticks < 165, "$player, $depth deep: ${way.ticks} ticks")
			assertTrue(way.highest <= 1.3, "$player, $depth deep: ${way.highest} up")
		}
	}

	@Test
	fun `a crossing takes what it is priced at`() {
		for (speed in listOf(0.1, 0.4)) for (depth in listOf(1, 3)) for (width in listOf(4, 8, 11, 16, 30)) {
			val kind = if (depth == 1) LiquidCells.WADE else LiquidCells.FLOAT
			val planned = width * LiquidPhysics(speed).ticks(kind, width.toDouble()) + LiquidPhysics.OUT_TICKS
			val ticks = cross(Player(speed, 1.2, 0), width, depth, 0.0, y = 99.5).ticks
			assertTrue(ticks / planned in 0.8..1.1, "Speed ${(speed * 1000).toInt()}, $depth deep, $width wide: planned $planned, took $ticks")
		}
	}

	@Test
	fun `out of lava as quickly as it goes`() {
		// From the edge, and 1 to 4 blocks away from it: hits of the lava come every 10 ticks.
		val limits = mapOf(0.0 to 14, 1.0 to 33, 2.0 to 58, 4.0 to 110)
		for (player in players) for (depth in listOf(1, 2, 5)) for ((away, limit) in limits) {
			val way = cross(player, 6, depth, 5.7 - away, lava, y = 99.2.coerceAtMost(100.0 - 0.8))
			assertTrue(way.inLiquid <= limit, "$player, $depth deep, $away away: ${way.inLiquid} ticks in lava")
			assertTrue(way.highest <= 1.3, "$player, $depth deep: ${way.highest} up")
		}
	}
}
