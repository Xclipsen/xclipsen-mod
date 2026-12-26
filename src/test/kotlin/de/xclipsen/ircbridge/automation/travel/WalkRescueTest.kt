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
	fun `a slow way, a push back and a turn are no stall`() {
		val rescue = WalkRescue()
		// Sneaking at Speed 100: 0.065 blocks a tick.
		repeat(100) { assertFalse(rescue.stands(it * 0.065, 100.0)) }
		// Pushed back three blocks, then up again at a walk.
		repeat(8) { assertFalse(rescue.stands(6.4 - it * 0.4, 100.0)) }
		repeat(40) { assertFalse(rescue.stands(3.3 + it * 0.1, 100.0), "after $it ticks") }
		// Standing for a turn of the camera, the keys up.
		repeat(30) { assertFalse(rescue.stands(7.2, 100.0, keys = false, turns = true)) }
		assertEquals(16, (1..16).first { rescue.stands(7.2, 100.0) })
	}

	@Test
	fun `to and fro is a stall, on the spot or over a longer stretch, and so is standing without a key, sooner still`() {
		val stutter = WalkRescue()
		stutter.stands(5.0, 100.0)
		assertEquals(16, (1..200).first { stutter.stands(4.5 + (it % 4) * 0.16, 100.0) })
		// The first way back up counts as getting on, it could be a push; the second one is the same again.
		val shuttle = WalkRescue()
		shuttle.stands(5.0, 100.0)
		assertEquals(22, (1..200).first { shuttle.stands(3.0 + (it % 10) * 0.2, 100.0) })
		val still = WalkRescue()
		still.stands(5.0, 100.0)
		assertEquals(8, (1..200).first { still.stands(5.0, 100.0, keys = false) })
		still.begin()
		still.stands(5.0, 100.0)
		assertEquals(60, (1..200).first { still.stands(5.0, 100.0, keys = false, turns = true) })
	}

	@Test
	fun `a jump only over a lip that no step gets over`() {
		fun jumps(world: BlockWorld, step: Double, jump: Double = 1.2): Boolean = WalkRescue.onlyJumps(world.cells, 0.69, 100.0, 0.5, 3.0, 0.2, step, jump)
		fun ground() = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState())
		val lip = ground().with(Blocks.STONE, 1, 100, 0)
		assertTrue(jumps(lip, 0.6))
		assertFalse(jumps(lip, 1.0), "Autostep")
		assertFalse(jumps(lip, 0.6, jump = 0.88), "Gravity Talisman")
		assertFalse(jumps(ground(), 0.6), "nothing in the way")
		assertFalse(jumps(ground().with(Blocks.STONE, 1, 100, 0).with(Blocks.STONE, 1, 101, 0), 0.6), "a wall")
		assertFalse(jumps(ground().with(Blocks.STONE, 1, 100, 0).with(Blocks.STONE, 0, 102, 0), 0.6), "no room above")
	}

	@Test
	fun `at one place a step back, a step aside, a jump`() {
		for (seed in 0L until 40) {
			val rescue = WalkRescue(random = Random(seed))
			assertEquals(Step.BACK_OFF, rescue.stall(tick = 0))
			assertTrue(rescue.run { assertTrue(rescue.forward <= 0 && rescue.left == 0 && !rescue.jump) } in 11..13)
			assertEquals(Step.STEP_ASIDE, rescue.stall(tick = 60, x = 2.0))
			assertTrue(rescue.run { assertTrue(rescue.forward <= 0 && !rescue.jump) } in 11..13)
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
			return rescue.stall(world, tick = 60, teleports = Teleports(warps = true))
		}
		fun ground() = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState())
		assertEquals(Step.JUMP, third(ground()))
		for (block in listOf(Blocks.COBWEB, Blocks.POWDER_SNOW, Blocks.WATER)) assertEquals(Step.WARP, third(ground().with(block, 0, 100, 0)), "$block")
		assertEquals(Step.WARP, third(ground().box(-12, 102, -12, 12, 102, 12, Blocks.STONE.defaultBlockState())), "ceiling")
		assertEquals(Step.WARP, third(BlockWorld().box(-12, 99, -12, 0, 99, 12, Blocks.STONE.defaultBlockState())), "hole ahead")
		val low = BlockWorld().box(-12, 99, -12, 0, 99, 12, Blocks.STONE.defaultBlockState()).box(1, 96, -12, 12, 96, 12, Blocks.STONE.defaultBlockState())
		assertEquals(Step.JUMP, third(low), "a floor three blocks lower")
	}

	@Test
	fun `then a hop, a jump, the warp, the alarm`() {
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
		rescue.stall(tick = 30)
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
	fun `a stalled step gets dear, then banned, and dear again once nothing else leads on`() {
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
		assertTrue(assertNotNull(way()).cost > path.cost + 50.0)
		assertFalse(rescue.giveIn())
		rescue.stall(tick = 30)
		rescue.ban(path, 1, 0.5, 0.5, start)
		assertNull(way())
		assertTrue(rescue.giveIn())
		assertTrue(assertNotNull(way()).cost > path.cost + 50.0)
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
	fun `from a ledge beside the way back onto the way`() {
		val world = BlockWorld().box(-2, 99, 0, 12, 99, 0, Blocks.STONE.defaultBlockState()).with(Blocks.STONE, 4, 100, 1)
		val cells = LongArray(8) { BlockPos.asLong(it, 100, 0) }
		val path = WalkPath.smooth(world.cells, WalkPath.Raw(cells, ByteArray(8), 0.0, 1.2))
		for (speed in listOf(0.1, 0.4)) for (seed in 0L until 5) {
			val body = BlockBody(world, 4.6, 101.0, 1.5, speed, 1.2).also { it.yaw = EAST }
			val rescue = WalkRescue(random = Random(seed))
			val ledge = assertNotNull(WalkCells.standingCell(world.cells, body.x, body.y, body.z))
			assertTrue(rescue.toWay(world.cells, path, 4.0, ledge, body.x, body.y, body.z))
			val ticks = drive(rescue, world, body)
			assertTrue(ticks < 30, "Speed $speed: $ticks ticks")
			assertEquals(100.0, body.y)
			assertEquals(BlockPos.asLong(4, 100, 0), WalkCells.standingCell(world.cells, body.x, body.y, body.z))
		}
		assertFalse(WalkRescue().toWay(world.cells, path, 0.0, cells[0], 0.5, 100.0, 0.5), "it stands there")
		assertFalse(WalkRescue().toWay(world.cells, path, 4.0, 0L, 4.5, 97.0, 1.5), "too high")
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
	fun `every step moves the body its way, about a block at every speed`() {
		for (speed in listOf(0.1, 0.2, 0.4, 0.5)) for (seed in 0L until 10) {
			val body = BlockBody(floor, 0.5, 100.0, 0.5, speed).also { it.yaw = EAST + 20f }
			val rescue = WalkRescue(random = Random(seed))
			rescue.stall()
			drive(rescue, floor, body)
			repeat(10) { body.tick(0, 0, false, false, false) }
			assertTrue(body.x in -0.8..0.0, "back to ${body.x} at $speed")
			body.x = 0.5
			body.z = 0.5
			rescue.stall(tick = 60)
			drive(rescue, floor, body)
			repeat(10) { body.tick(0, 0, false, false, false) }
			assertTrue(hypot(body.x - 0.5, body.z - 0.5) in 0.5..1.3 && abs(body.z - 0.5) > 0.3 && body.x < 0.5, "aside to ${body.x} ${body.z} at $speed")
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
		WalkPath.smooth(floor.cells, WalkPath.Raw(cells.map { BlockPos.asLong(it.first, 100, it.second) }.toLongArray(), ByteArray(cells.size) { WalkCells.WALK.toByte() }, 0.0, 0.6))

	private companion object {
		const val EAST = -90.0f
	}
}
