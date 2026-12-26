package de.xclipsen.ircbridge.automation.travel

import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
		var inLiquid = 0
		var highest = 0.0
		var arrived = 0
		for (tick in 1..600) {
			val deep = maxOf(body.waterHeight, body.lavaHeight)
			if (deep > 0.0) inLiquid = tick
			val state = LiquidSteering.State(
				deep, body.eyesInWater, body.onGround, body.swimming, wades = depth == 1,
				long = liquid === water && LiquidPhysics(player.speed).swims(width.toDouble()), left = width - BlockBody.HALF - body.x, rise = depth.toDouble(), player.step,
			)
			val keys = LiquidSteering.keys(state)
			if (!keys.pitch.isNaN()) body.pitch = keys.pitch
			body.tick(forward = if (keys.forward) 1 else 0, jump = keys.jump, sprint = keys.sprint)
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
			val state = LiquidSteering.State(4.8, eyesUnder = true, onGround = true, swimming = false, wades = false, long = false, left = 4.0, rise = 5.0, player.step)
			assertFalse(LiquidSteering.keys(state).forward)
			assertTrue(LiquidSteering.keys(state).jump)
			assertTrue(cross(player, 6, 5, 2.7).ticks < 80, "$player")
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
