package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.WalkRescue.Step
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The way out of a stall ([WalkRescue]) on real blocks, moved by a [BlockBody]. The feet want to go east (+x). */
class WalkRescueTest {
	init {
		BlockWorld.boot()
	}

	private val floor = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState())

	private fun BlockWorld.with(block: Block, x: Int, y: Int, z: Int): BlockWorld = set(x, y, z, block.defaultBlockState())

	private class Teleports(var hops: Boolean = false, var warps: Boolean = false) {
		var hopped = 0
		var warped = 0
	}

	private fun WalkRescue.stall(
		world: BlockWorld = floor, tick: Long = 0, x: Double = 0.5, y: Double = 100.0, z: Double = 0.5, dx: Double = 1.0, dz: Double = 0.0,
		remaining: Double = 100.0, teleports: Teleports = Teleports(), hurt: Boolean = false,
	): Step = next(
		world.cells, tick, x, y, z, dx, dz, remaining, { teleports.hops.also { teleports.hopped++ } }, { teleports.warps.also { teleports.warped++ } }, hurt,
	)

	/** Ticks of the step under way for a body that stays where it is, and the ticks jump was held. */
	private fun WalkRescue.run(world: BlockWorld = floor, x: Double = 0.5, y: Double = 100.0, z: Double = 0.5, each: () -> Unit = {}): Int {
		var ticks = 0
		while (tick(world.cells, x, y, z, EAST, true)) {
			ticks++
			each()
		}
		return ticks
	}

	private fun ticksUntilStall(rescue: WalkRescue, held: Boolean = false): Int = (1..200).first { rescue.stands(5.0, 100.0, held) }

	@Test
	fun `sixteen ticks without progress are a stall, sixty in a cobweb`() {
		val rescue = WalkRescue()
		assertFalse(rescue.stands(5.0, 100.0))
		assertEquals(16, ticksUntilStall(rescue))
		rescue.begin()
		rescue.stands(5.0, 100.0)
		assertEquals(60, ticksUntilStall(rescue, held = true))
		assertTrue(WalkRescue.held(BlockWorld().with(Blocks.COBWEB, 0, 101, 0).cells, 0.5, 100.0, 0.5))
		assertFalse(WalkRescue.held(BlockWorld().with(Blocks.SWEET_BERRY_BUSH, 0, 100, 0).cells, 0.5, 100.0, 0.5))
	}

	@Test
	fun `ticks in the air, of an aimed warp and right after a teleport do not count`() {
		val rescue = WalkRescue()
		rescue.stands(5.0, 100.0)
		repeat(15) { assertFalse(rescue.stands(5.1, 100.0)) }
		repeat(30) { assertFalse(rescue.stands(5.1, 99.0 - it)) }
		assertTrue(rescue.stands(5.1, 70.0))
		rescue.begin()
		repeat(100) { assertFalse(rescue.stands(5.0, 100.0, waits = true)) }
		rescue.landed()
		assertEquals(20 + 16, ticksUntilStall(rescue))
	}

	@Test
	fun `at one place back, aside, jump`() {
		for (seed in 0L until 40) {
			val rescue = WalkRescue(random = Random(seed))
			assertEquals(Step.BACK_OFF, rescue.stall(tick = 0))
			assertTrue(rescue.run { assertTrue(rescue.forward <= 0 && rescue.left == 0 && !rescue.jump) } in 7..9)
			assertEquals(Step.STEP_ASIDE, rescue.stall(tick = 60, x = 2.0))
			assertTrue(rescue.run { assertTrue(rescue.forward <= 0 && !rescue.jump) } in 9..11)
			assertEquals(Step.JUMP, rescue.stall(tick = 120, x = 1.0, z = 1.5))
			var jumps = 0
			assertTrue(rescue.run { if (rescue.jump) jumps++ } in 11..13)
			assertEquals(3, jumps)
		}
	}

	@Test
	fun `another place or a later time begins again`() {
		val rescue = WalkRescue()
		assertEquals(Step.BACK_OFF, rescue.stall(tick = 0))
		assertEquals(Step.BACK_OFF, rescue.stall(tick = 60, x = 3.6))
		assertEquals(Step.STEP_ASIDE, rescue.stall(tick = 260, x = 3.6))
		assertEquals(Step.BACK_OFF, rescue.stall(tick = 461, x = 3.6))
		assertEquals(Step.BACK_OFF, rescue.stall(tick = 470, x = 3.6, y = 104.0))
	}

	@Test
	fun `aside goes to the wider side, the other one the next time, and is left out without one`() {
		// Facing east, north (-z) is left. A wall one block to the north leaves 0.2.
		val north = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState()).box(-3, 100, -2, 3, 102, -1, Blocks.STONE.defaultBlockState())
		repeat(20) { seed ->
			val rescue = WalkRescue(random = Random(seed.toLong()))
			rescue.stall(north)
			assertEquals(Step.STEP_ASIDE, rescue.stall(north, tick = 30))
			rescue.run(north) { assertTrue(rescue.left <= 0) }
		}
		val both = BlockWorld().box(-12, 99, 0, 12, 99, 0, Blocks.STONE.defaultBlockState()).box(-3, 100, -1, 3, 102, -1, Blocks.STONE.defaultBlockState())
			.box(-3, 100, 1, 3, 102, 1, Blocks.STONE.defaultBlockState())
		val rescue = WalkRescue()
		rescue.stall(both)
		assertNotEquals(Step.STEP_ASIDE, rescue.stall(both, tick = 30))
		for (seed in 0L until 20) {
			val open = WalkRescue(random = Random(seed))
			val sides = List(2) { round ->
				open.stall(tick = round * 1000L)
				open.stall(tick = round * 1000L + 30)
				var side = 0
				open.run { if (open.left != 0) side = open.left }
				side
			}
			assertEquals(0, sides.sum(), "sides $sides")
		}
	}

	@Test
	fun `no jump in a cobweb, powder snow or water, under a low ceiling or towards a hole`() {
		fun third(world: BlockWorld): Step {
			val rescue = WalkRescue()
			rescue.stall(world)
			rescue.stall(world, tick = 30)
			return rescue.stall(world, tick = 60, teleports = Teleports(hops = true))
		}
		fun ground() = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState())
		assertEquals(Step.JUMP, third(ground()))
		for (block in listOf(Blocks.COBWEB, Blocks.POWDER_SNOW, Blocks.WATER)) assertEquals(Step.HOP, third(ground().with(block, 0, 100, 0)), "$block")
		assertEquals(Step.HOP, third(ground().box(-12, 102, -12, 12, 102, 12, Blocks.STONE.defaultBlockState())), "ceiling")
		assertEquals(Step.HOP, third(BlockWorld().box(-12, 99, -12, 0, 99, 12, Blocks.STONE.defaultBlockState())), "hole ahead")
		val low = BlockWorld().box(-12, 99, -12, 0, 99, 12, Blocks.STONE.defaultBlockState()).box(1, 96, -12, 12, 96, 12, Blocks.STONE.defaultBlockState())
		assertEquals(Step.JUMP, third(low), "a floor three blocks lower")
	}

	@Test
	fun `then a hop, then the warp, then the alarm`() {
		val teleports = Teleports(hops = true, warps = true)
		val rescue = WalkRescue()
		val steps = List(6) { rescue.stall(tick = it * 40L, teleports = teleports) }
		assertEquals(Step.entries, steps)
		assertEquals(1, teleports.hopped)
		assertEquals(1, teleports.warped)
	}

	@Test
	fun `without a warp the feet try once more on the other side, then the alarm`() {
		for (seed in 0L until 20) {
			val rescue = WalkRescue(random = Random(seed))
			val sides = ArrayList<Int>()
			val steps = List(7) {
				val step = rescue.stall(tick = it * 25L)
				var side = 0
				if (step == Step.STEP_ASIDE) {
					rescue.run { if (rescue.left != 0) side = rescue.left }
					sides += side
				}
				step
			}
			assertEquals(listOf(Step.BACK_OFF, Step.STEP_ASIDE, Step.JUMP, Step.BACK_OFF, Step.STEP_ASIDE, Step.JUMP, Step.ALARM), steps)
			assertEquals(2, sides.size)
		}
	}

	@Test
	fun `after the warp a new start, and no second round`() {
		val banned = LongOpenHashSet()
		val rescue = WalkRescue(banned)
		val path = path(0 to 0, 1 to 0, 2 to 0, 3 to 0)
		rescue.stall()
		rescue.ban(path, 1, 0.5, 0.5, null)
		assertEquals(1, banned.size)
		rescue.warpedOut()
		assertTrue(banned.isEmpty())
		assertEquals(listOf(Step.BACK_OFF, Step.STEP_ASIDE, Step.JUMP, Step.ALARM), List(4) { rescue.stall(tick = 1000 + it * 40L) })
	}

	@Test
	fun `what hurts is left by a teleport at once`() {
		val rescue = WalkRescue()
		assertFalse(rescue.hurts(100))
		assertFalse(rescue.hurts(130))
		assertTrue(rescue.hurts(140))
		assertEquals(Step.HOP, rescue.stall(hurt = true, teleports = Teleports(hops = true)))
		assertEquals(Step.WARP, WalkRescue().stall(hurt = true, teleports = Teleports(warps = true)))
	}

	@Test
	fun `a trip that stalls everywhere without getting nearer ends`() {
		val rescue = WalkRescue()
		val teleports = Teleports(hops = true)
		val steps = List(20) { rescue.stall(tick = it * 1000L, x = it * 5.0, remaining = 100.0, teleports = teleports) }
		assertEquals(Step.BACK_OFF, steps[11])
		assertEquals(Step.HOP, steps[12])
		assertEquals(Step.ALARM, steps[14])
		val nearer = WalkRescue()
		repeat(30) { assertEquals(Step.BACK_OFF, nearer.stall(tick = it * 1000L, x = it * 5.0, remaining = 400.0 - it * 5.0, teleports = teleports)) }
	}

	@Test
	fun `a stalled step is banned, and dear once nothing else leads on`() {
		val banned = LongOpenHashSet()
		val rescue = WalkRescue(banned)
		// A corridor one block wide: the only way is the banned one.
		val grid = WalkGrid.floor(0, 7, 0, 0)
		val start = BlockPos.asLong(0, 100, 0)
		val goal = BlockPos.asLong(7, 100, 0)
		fun way(): WalkPath? = WalkSearch(grid, start, goal, bannedEdges = banned, floorCost = rescue::price).also { it.runAll() }.partialPath()
			?.takeIf { it.cells.last() == goal }?.let { WalkPath.smooth(grid, it) }
		val path = assertNotNull(way())
		rescue.stall()
		rescue.ban(path, 1, 0.5, 0.5, start)
		assertNull(way())
		assertTrue(rescue.giveIn())
		val dear = assertNotNull(way())
		assertTrue(dear.cost > path.cost + 50.0)
		assertFalse(rescue.giveIn())
		assertEquals(0.0, rescue.price(0, 100, 0))
	}

	@Test
	fun `from the top of a fence to the nearest known floor`() {
		for (block in listOf(Blocks.OAK_FENCE, Blocks.COBBLESTONE_WALL, Blocks.CAULDRON, Blocks.COMPOSTER, Blocks.OAK_FENCE_GATE)) for (step in listOf(0.6, 1.2)) {
			val world = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState()).with(block, 0, 100, 0)
			val body = BlockBody(world, 0.5, 102.0, 0.5, 0.4, step)
			repeat(20) { body.tick(0, 0, false, false, false) }
			assertNull(WalkCells.standingCell(world.cells, body.x, body.y, body.z), "$block")
			val rescue = WalkRescue()
			assertTrue(rescue.toKnownCell(world.cells, body.x, body.y, body.z))
			val ticks = drive(rescue, world, body)
			assertTrue(ticks <= 30, "$block step $step: $ticks ticks")
			assertNotNull(WalkCells.standingCell(world.cells, body.x, body.y, body.z), "$block step $step at ${body.x} ${body.y} ${body.z}")
		}
		assertFalse(WalkRescue().toKnownCell(BlockWorld().with(Blocks.OAK_FENCE, 0, 100, 0).cells, 0.5, 101.5, 0.5))
	}

	@Test
	fun `backing off holds at an edge`() {
		for (behind in listOf(0.4, 0.8, 1.2, 1.5, 1.7, 2.5)) for (speed in listOf(0.1, 0.2, 0.4, 0.5)) for (step in listOf(0.6, 1.2)) for (seed in 0L until 5) {
			val world = BlockWorld().box(0, 99, -5, 12, 99, 5, Blocks.STONE.defaultBlockState())
			val body = BlockBody(world, behind, 100.0, 0.5, speed, step).also { it.yaw = EAST }
			val rescue = WalkRescue(random = Random(seed))
			rescue.stall(world, x = body.x)
			drive(rescue, world, body)
			// The walker holds the edge until the feet stand, then lets go.
			repeat(12) { body.tick(0, 0, false, false, true) }
			repeat(20) { body.tick(0, 0, false, false, false) }
			assertEquals(100.0, body.y, "edge $behind behind at speed $speed, step $step")
		}
	}

	@Test
	fun `every step moves the body its way`() {
		for (speed in listOf(0.1, 0.4)) for (seed in 0L until 10) {
			val body = BlockBody(floor, 0.5, 100.0, 0.5, speed).also { it.yaw = EAST + 20f }
			val rescue = WalkRescue(random = Random(seed))
			rescue.stall()
			drive(rescue, floor, body)
			assertTrue(body.x < 0.0, "back to ${body.x}")
			body.x = 0.5
			body.z = 0.5
			rescue.stall(tick = 60)
			drive(rescue, floor, body)
			assertTrue(hypot(body.x - 0.5, body.z - 0.5) > 0.5 && abs(body.z - 0.5) > 0.4 && body.x < 0.5, "aside to ${body.x} ${body.z}")
		}
	}

	/** Runs the step under way on [body]: the ticks it took. */
	private fun drive(rescue: WalkRescue, world: BlockWorld, body: BlockBody): Int {
		val autostep = body.stepHeight
		var ticks = 0
		var sinceSneak = 99
		while (rescue.tick(world.cells, body.x, body.y, body.z, body.yaw, body.onGround)) {
			// The Autostep talisman is off for a few ticks around a sneak, and only after the server saw it.
			body.stepHeight = if (sinceSneak in 1..4 || rescue.sneak && sinceSneak <= 4) 0.6 else autostep
			body.tick(rescue.forward, rescue.left, rescue.jump, false, rescue.sneak)
			sinceSneak = if (rescue.sneak) 1 else sinceSneak + 1
			ticks++
		}
		return ticks
	}

	private fun path(vararg cells: Pair<Int, Int>): WalkPath =
		WalkPath.smooth(floor.cells, WalkPath.Raw(cells.map { BlockPos.asLong(it.first, 100, it.second) }.toLongArray(), ByteArray(cells.size) { WalkCells.WALK.toByte() }, 0.0))

	private companion object {
		const val EAST = -90.0f
	}
}
