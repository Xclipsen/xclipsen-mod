package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A run takes bends and the rise behind a drop as a player does: no bump, and no time lost for it. */
class WalkPaceTest {
	@Test
	fun `a run bumps into nothing in a bend`() {
		for (width in 1..3) for (speed in SPEEDS) {
			val walls = bends("walls", width) { x, z -> box(x, 99, z, x, 102, z) }
			val ledge = bends("a ledge over nothing", width) { x, z -> clear(x, 98, z) }
			val lava = bends("a rim in lava", width) { x, z -> set(x, 98, z).set(x, 99, z, WalkGrid.LAVA) }
			for ((course, slower) in listOf(walls to 16.0, ledge to 33.0, lava to 50.0)) check(course, speed, AUTOSTEP, 0, slower)
		}
	}

	@Test
	fun `a path through lava and around a wall is run with hardly a stop`() {
		// Crimson Isle, from -429, 74, -574 to -379, 74, -583: ~ is lava, X a wall, # the ground, at the bends one block wide.
		val rows = listOf(
			"#~~~~~##~##~##~~##~~##~~~~~~~~~~~~~~##########XXXXX###X",
			"##~~~###~~##~~~~~~#~#~~~~~~~~~~~~~~~####~~~~###XXXX####",
			"###########~~~~~~~###~~~~~~~~~~~~~~~###~~~~~~~#########",
			"#~~~#######~~~~~~~~##~~~~~~~~~~~~~~###~~~~~~~~~###~~~~~",
			"#~~~~######~~~~~~~~##~~~~~~~~~~~~~~###~~~~~~~~~~#~~~~~~",
			"~~~~~~~####~~~~~~~~###~~~~~~~~~~~~###~~~~~~~~~~~#~~~~~~",
			"~~~XX~~#XX##~~~~~~~###~~~~~~~~~~~####~~~~~~~~~~~#~~~~~~",
			"#~~XX~~#XX##~~~~~~~####~~~~~~~~######~~~~~~~~~~~##~~~~~",
			"#~~~~XXX#####~~~~~#######~~~##########~~~~~~~~~####~~~~",
			"##~~~XXX#####~~~~##############~~~####~~~~~~~~~######~~",
			"~####XXX##########~~~####~~###~~~~~~###~~~~~~~###~~####",
			"~~#XX###XX#######~~~~~###~~~##~~~~~~~####~~~####~~~~##~",
			"~~#XX###XX########~~~~###~~##~~~~~~~~############~~~##~",
			"~~##########~~~##XX~~#XX##~##~~~~~~~~#~~~####XX###XX#~~",
			"~~##########~~~~#XX###XX######~~~~~~##~~#####XX###XX#~~",
			"~####~~~####~~~~~##XXX########~~~~~~######~~###XXX#####",
		)
		val stands = stands(rows, 2.3, 10.7, cell(52, 100, 1))
		assertTrue(stands <= 15, "$stands ticks stood still in 25 walks")
	}

	@Test
	fun `a run between lava on both sides hardly stops`() {
		// The shore of the Crimson Isle from -448, 113, -455 on: s is soul sand, L lava that stands up to the feet.
		val rows = listOf(
			"######XXXXXXXXXX######sss",
			"#######XXXXXXXXX###ss#s~~",
			"#########XXXXXss~~~~s#~~~",
			"###########XXXs~~~~~~ss~~",
			"######ss#~####~~~~~~~##s~",
			"###ss#s~~~~s##~~~~~~###ss",
			"#~L~ss~~~~~~##s~~~#####s",
			"~~L~~#s~~~~~#s###ss####s~",
			"~~~~~##s~~~#s~~##s~L##s~~",
			"s~~~L###s#s~~~~#~~~~##~~~",
			"#s#~##s####~~~~~#~~~~s##~",
			"#####s~~~###~~~~##~~~s###",
		)
		val stands = stands(rows, 2.3, 3.5, cell(23, 100, 6))
		assertTrue(stands <= 25, "$stands ticks stood still in 25 walks")
	}

	/** The ticks in which 25 bodies stand on their way from around [fromX], [fromZ] to [to] over the ground of [rows], out of the lava all of them. */
	private fun stands(rows: List<String>, fromX: Double, fromZ: Double, to: Long): Int {
		val width = rows.maxOf { it.length }
		val grid = WalkGrid(80).box(-1, 98, -1, width, 102, rows.size).carve(0, 99, 0, width - 1, 102, rows.size - 1)
		for ((z, row) in rows.withIndex()) for ((x, block) in row.withIndex()) when (block) {
			'~' -> grid.set(x, 99, z, WalkGrid.LAVA)
			'L' -> grid.box(x, 99, z, x, 100, z, WalkGrid.LAVA)
			'X' -> grid.box(x, 99, z, x, 102, z)
			's' -> grid.set(x, 99, z, WalkGrid.SOUL_SAND)
			else -> grid.set(x, 99, z)
		}
		var stands = 0
		for (speed in SPEEDS) for (start in 0..4) {
			val name = "speed $speed, start $start"
			val body = WalkBody(grid, fromX + start * 0.1, 100.0, fromZ - start * 0.1, speed)
			body.stepHeight = AUTOSTEP
			val pace = WalkPhysics(speed = speed).runSpeed
			var x = body.x
			var z = body.z
			val outcome = assertNotNull(walk(grid, body, to, 900, WalkPhysics(stepHeight = AUTOSTEP, speed = speed)) { tick, _ ->
				assertTrue(body.y > 99.8, "$name: in the lava at $x $z")
				// Not where it sets off and comes to rest.
				if (tick > 5 && x < BlockPos.getX(to) - 2.0 && hypot(body.x - x, body.z - z) < 0.1 * pace) stands++
				x = body.x
				z = body.z
			}, name)
			assertTrue(outcome.arrived, name)
		}
		return stands
	}

	@Test
	fun `a run does not hit the far side of a trench`() {
		for (gap in 2..5) for (speed in SPEEDS) check(trenches(gap), speed, AUTOSTEP, if (gap == 3) 1 else 0, 33.0)
	}

	@Test
	fun `without Autostep a run gets around bends and through trenches as well`() {
		val courses = (1..3).map { width -> bends("walls", width) { x, z -> box(x, 99, z, x, 102, z) } } + (2..5).map(::trenches)
		for (course in courses) for (speed in SPEEDS) assertNotNull(run(course, speed, VANILLA_STEP), "${course.name}, speed $speed")
	}

	@Test
	fun `round a hairpin a run lets the camera come first`() {
		val blind = listOf(0.2, 0.4).associateWith { speed -> (1..3).map { apart -> (1L..6L).sumOf { blind(hairpins(apart), speed, it) } } }
		assertTrue(blind.values.flatten().sum() < 400, "$blind ticks, 30 hairpins each")
	}

	@Test
	fun `keys are turned in front of a rise but never on a free way`() {
		val grid = trenches(2).grid
		assertTrue(turns(grid, speed = 0.4, stepHeight = AUTOSTEP, from = 4.0, to = 10.0) > 0)
		val plain = WalkGrid(80).box(-5, 99, -1, 80, 99, 1).box(-5, 100, 2, 80, 102, 2)
		for (speed in SPEEDS) assertEquals(0, turns(plain, speed, AUTOSTEP, from = 0.0, to = 40.0), "speed $speed")
	}

	@Test
	fun `the run up to a jump is left as it is`() {
		assertEquals(0, turns(trenches(2).grid, speed = 0.4, stepHeight = VANILLA_STEP, from = 6.0, to = 10.0))
	}

	@Test
	fun `a planned drop is no trouble ahead`() {
		for (depth in listOf(3, 8, 25, 50)) for (speed in SPEEDS) {
			val grid = WalkGrid(30).box(-5, 99, -3, 10, 99, 3).box(11, 99 - depth, -3, 80, 99 - depth, 3)
			val end = cell(67, 100 - depth, 0)
			assertEquals(0, turns(grid, speed, AUTOSTEP, from = 2.0, to = 11.2, end = end), "$depth deep, speed $speed")
		}
	}

	@Test
	fun `a run down the stairs lands on the stairs behind the corner`() {
		for (width in 1..4) for (first in listOf(2, 4)) for (second in listOf(3, 8)) for (below in listOf(2, 3, 5)) for (speed in SPEEDS) {
			val course = stairway(width, first, second, below)
			val body = WalkBody(course.grid, BlockPos.getX(course.from) + 0.5, BlockPos.getY(course.from).toDouble(), BlockPos.getZ(course.from) + 0.5, speed)
			body.stepHeight = AUTOSTEP
			body.yaw = EtherwarpRays.yawOf(1.0, 0.0)
			val landings = ArrayList<Pair<Double, Double>>()
			var flew = false
			val outcome = assertNotNull(walk(course.grid, body, course.to, 400, WalkPhysics(stepHeight = AUTOSTEP, speed = speed)) { _, _ ->
				if (body.onGround && flew) landings += body.x to body.z
				flew = !body.onGround
			}, course.name)
			assertTrue(outcome.arrived, "${course.name}, speed $speed: stuck at ${outcome.at}")
			for ((x, z) in landings) {
				val beside = beside(outcome.path, x, z)
				assertTrue(beside <= WalkFollower.OFF_PATH + 0.1, "${course.name}, speed $speed: lands $beside beside the way at $x $z")
			}
		}
	}

	@Test
	fun `the run into water of the way is left as it is`() {
		for (width in 2..6) for (bank in 0..2) for (speed in SPEEDS) {
			val river = WalkGrid(80).box(-5, 90, -1, 80, 99, 1).carve(20, 97, -1, 19 + width, 99 + bank, 1).box(20, 97, -1, 19 + width, 99, 1, WalkGrid.WATER)
			if (bank > 0) river.box(-5, 100, -1, 19, 99 + bank, 1)
			val turned = turns(river, speed, AUTOSTEP, from = 8.0, to = 20.0, WaterWay(LiquidPhysics(speed)), floor = 100 + bank)
			assertEquals(0, turned, "a river of $width, $bank below its bank, speed $speed")
		}
	}

	@Test
	fun `without Autostep a run jumps up a way of blocks and around its corners`() {
		for (width in 1..2) for (every in 1..2) for (boost in listOf(0, 4)) for (speed in SPEEDS) {
			val course = rises(width, legs = 6, leg = 5, every)
			val outcome = jumps(course, speed, boost)
			assertTrue(outcome.arrived, "${course.name}, speed $speed, Jump Boost $boost: stuck at ${outcome.at}")
		}
	}

	@Test
	fun `a high jump goes on over the next blocks`() {
		val course = rises(3, legs = 1, leg = 26, every = 2)
		for (speed in SPEEDS) {
			val ticks = jumps(course, speed, boost = 4).ticks
			val free = course.length / WalkPhysics(speed = speed).runSpeed
			assertTrue(ticks <= free + 120.0, "speed $speed: $ticks ticks, $free on level ground")
		}
	}

	@Test
	fun `a run takes off with the keys it was priced with or not at all`() {
		val fire = WarpBlockInfo(WarpBlocks.HARMFUL, TransmissionFlags.PASSABLE, DoubleArray(0), "fire")
		// Up a block at x 10, beside it a fire, harm on the ground or nothing.
		val beside = listOf<Pair<String, WalkGrid.() -> Unit>>(
			"a fire" to { box(10, 100, -1, 20, 100, -1).box(10, 101, -1, 20, 101, -1, fire) },
			"magma" to { box(10, 100, -1, 20, 100, -1, WalkGrid.MAGMA) },
			"an edge" to {},
		)
		for ((name, add) in beside) {
			val grid = WalkGrid(80).box(-5, 99, 0, 9, 99, 0).box(10, 100, 0, 30, 100, 0).apply(add)
			var leaps = 0
			for (speed in SPEEDS) for (boost in listOf(0, 4)) {
				val physics = WalkPhysics(speed = speed, jumpStrength = 0.42 + 0.1 * boost, safeFallDistance = 3.0 + boost)
				val search = WalkSearch(grid, cell(-3, 100, 0), cell(28, 101, 0), physics = physics)
				assertEquals(WalkSearch.Status.FOUND, search.runAll())
				val path = WalkPath.smooth(grid, assertNotNull(search.partialPath()))
				for (step in 0 until 200) for (side in -2..2) {
					val follower = WalkFollower(grid, path, physics = physics)
					val body = WalkSteering.Body()
					body.x = 5.0 + step * 0.025
					body.y = 100.0
					body.z = 0.5 + side * 0.12
					body.vx = physics.runSpeed * WalkFollower.NORMAL_FRICTION * 0.91
					body.onGround = true
					body.sprinting = true
					body.stepHeight = VANILLA_STEP
					body.physics = physics
					body.yaw = EtherwarpRays.yawOf(1.0, 0.0)
					body.targetYaw = body.yaw
					repeat(path.waypoints.size) { follower.update(body.x, body.y, body.z, body.vx, 0.0, onGround = true) }
					val steer = follower.update(body.x, body.y, body.z, body.vx, 0.0, onGround = true)
					if (steer.jump) continue
					val priced = WalkPace(grid, follower).leap(body, WalkSteering(grid))
					val steering = WalkSteering(grid)
					steering.update(steer, body)
					if (!steering.jump) continue
					leaps++
					val at = "$name, speed $speed, Jump Boost $boost, at ${body.x} ${body.z}"
					val keys = WalkSteering(grid)
					keys.head(steer, body, assertNotNull(priced, at))
					assertEquals(keys.forward to keys.left, steering.forward to steering.left, at)
				}
			}
			assertTrue(leaps > 1000, "$name: $leaps leaps")
		}
	}

	private fun jumps(course: Course, speed: Double, boost: Int): WalkOutcome {
		val physics = WalkPhysics(speed = speed, jumpStrength = 0.42 + 0.1 * boost, safeFallDistance = 3.0 + boost)
		val body = WalkBody(course.grid, BlockPos.getX(course.from) + 0.5, BlockPos.getY(course.from).toDouble(), BlockPos.getZ(course.from) + 0.5, speed)
		body.jumpStrength = physics.jumpStrength
		body.yaw = EtherwarpRays.yawOf(1.0, 0.0)
		return assertNotNull(walk(course.grid, body, course.to, 900, physics), course.name)
	}

	/** Of the bodies at full speed towards +x between [from] and [to] on [grid], how many get their keys turned or let go. */
	private fun turns(
		grid: WalkGrid, speed: Double, stepHeight: Double, from: Double, to: Double, water: WaterWay? = null, floor: Int = 100, end: Long = cell(67, 100, 0),
	): Int {
		val physics = WalkPhysics(stepHeight = stepHeight, speed = speed, featherFalling = 10)
		val search = WalkSearch(grid, cell(-3, floor, 0), end, physics = physics, water = water)
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		val path = WalkPath.smooth(grid, assertNotNull(search.partialPath()))
		var turned = 0
		var x = from
		while (x < to) {
			val y = if (WalkEdges.supported(grid, x, floor.toDouble(), 0.5)) floor.toDouble() else floor - 1.0
			val follower = WalkFollower(grid, path, physics = physics)
			val body = WalkSteering.Body()
			body.x = x
			body.y = y
			body.z = 0.5
			body.vx = physics.runSpeed * WalkFollower.NORMAL_FRICTION * 0.91
			body.sprinting = true
			body.stepHeight = stepHeight
			body.physics = physics
			body.yaw = EtherwarpRays.yawOf(1.0, 0.0)
			body.targetYaw = body.yaw
			// Once for each waypoint on the way here.
			repeat(path.waypoints.size) { follower.update(x, y, 0.5, body.vx, 0.0, onGround = true) }
			if (WalkPace(grid, follower).turn(body, WalkSteering(grid)) != 0.0f) turned++
			x += 0.1
		}
		return turned
	}

	private fun check(course: Course, speed: Double, stepHeight: Double, bumps: Int, slower: Double) {
		val name = "${course.name}, speed $speed"
		val run = assertNotNull(run(course, speed, stepHeight), name)
		assertTrue(run.bumps <= bumps, "$name: ${run.bumps} bumps")
		val free = course.length / WalkPhysics(speed = speed).runSpeed
		assertTrue(run.ticks <= free + slower, "$name: ${run.ticks} ticks, $free without bends")
	}

	/** What one walk did: its ticks, those it bumped and lost most of its speed in, those below the ground of the way, and its key changes. */
	internal class Run(val ticks: Int, val bumps: Int, val below: Int, val keys: Int)

	internal class Course(val name: String, val grid: WalkGrid, val from: Long, val to: Long, val length: Double)

	/** The body of [speed] (movement attribute) and [stepHeight] on [course]; null when it does not arrive. */
	internal fun run(course: Course, speed: Double, stepHeight: Double, seed: Long = 1L): Run? {
		val body = WalkBody(course.grid, BlockPos.getX(course.from) + 0.5, BlockPos.getY(course.from).toDouble(), BlockPos.getZ(course.from) + 0.5, speed)
		body.stepHeight = stepHeight
		body.yaw = EtherwarpRays.yawOf(1.0, 0.0)
		val physics = WalkPhysics(stepHeight = stepHeight, speed = speed)
		var bumps = 0
		var below = 0
		var keys = 0
		var fast = 0.0
		var last = 0 to 0
		var x = body.x
		var y = body.y
		var z = body.z
		val outcome = walk(course.grid, body, course.to, 900, physics, random = java.util.Random(seed)) { _, steering ->
			val moved = hypot(body.x - x, body.z - z)
			if (body.collided && body.y <= y + 0.05 && fast > 0.5 * physics.runSpeed && moved < 0.45 * fast) bumps++
			if (body.y < 99.4) below++
			if (steering.forward to steering.left != last) keys++
			last = steering.forward to steering.left
			fast = moved
			x = body.x
			y = body.y
			z = body.z
		} ?: return null
		return if (outcome.arrived) Run(outcome.ticks, bumps, below, keys) else null
	}

	/** Five legs of 14 blocks, [width] wide, with a bend of 90 degrees after each, left and right by turns; [beside] sets what is next to it. */
	internal fun bends(name: String, width: Int, beside: WalkGrid.(Int, Int) -> Unit): Course {
		val cells = LinkedHashSet<Pair<Int, Int>>()
		var x = 0
		var z = 0
		var end = 0 to 0
		for (leg in 0 until 5) repeat(14) {
			for (a in 0 until width) for (b in 0 until width) cells += x + a to z + b
			end = x to z
			if (leg % 2 == 0) x++ else z++
		}
		val grid = WalkGrid(80)
		for (at in -8..50) for (bt in -8..50) if (at to bt in cells) grid.set(at, 99, bt) else grid.beside(at, bt)
		return Course("$name, $width wide", grid, cell(0, 100, 0), cell(end.first, 100, end.second), 70.0)
	}

	/** Six legs of 14 blocks to and fro between walls, [apart] blocks beside each other. */
	private fun hairpins(apart: Int): Course {
		val grid = WalkGrid.floor(z1 = 40).box(-20, 100, -20, 40, 102, 40)
		for (leg in 0 until 6) {
			grid.carve(0, 100, leg * apart * 2, 14, 102, leg * apart * 2)
			val end = if (leg % 2 == 0) 14 else 0
			if (leg < 5) grid.carve(end, 100, leg * apart * 2, end, 102, (leg + 1) * apart * 2)
		}
		return Course("hairpins", grid, cell(0, 100, 0), cell(0, 100, apart * 10), 0.0)
	}

	/** Ticks of a run on [course] with the forward key down while the view is more than 60 degrees off where the body is 2.5 blocks on. */
	private fun blind(course: Course, speed: Double, seed: Long): Int {
		val body = WalkBody(course.grid, BlockPos.getX(course.from) + 0.5, 100.0, BlockPos.getZ(course.from) + 0.5, speed)
		body.yaw = -90.0f
		val ticks = ArrayList<DoubleArray>()
		val outcome = assertNotNull(walk(course.grid, body, course.to, 900, random = java.util.Random(seed)) { _, keys -> ticks += doubleArrayOf(body.x, body.z, body.yaw.toDouble(), keys.forward.toDouble()) })
		assertTrue(outcome.arrived, "${course.name}: ${outcome.at}")
		return ticks.indices.count { from ->
			var gone = 0.0
			val to = (from + 1 until ticks.size).firstOrNull { gone += hypot(ticks[it][0] - ticks[it - 1][0], ticks[it][1] - ticks[it - 1][1]); gone >= 2.5 }
			val dx = if (to == null) 0.0 else ticks[to][0] - ticks[from][0]
			val dz = if (to == null) 0.0 else ticks[to][1] - ticks[from][1]
			ticks[from][3] > 0.0 && hypot(dx, dz) >= 1.0 && abs(Mth.wrapDegrees(EtherwarpRays.yawOf(dx, dz) - ticks[from][2].toFloat())) > 60.0f
		}
	}

	/** A trench across the way every 12 blocks, one block deep and [gap] long: down one and up one again. */
	internal fun trenches(gap: Int): Course {
		val grid = WalkGrid(80).box(-5, 98, -1, 80, 98, 1)
		for (x in -5..80) if (x < 8 || (x - 8) % 12 >= gap) grid.box(x, 99, -1, x, 99, 1)
		return Course("trenches of $gap", grid, cell(-3, 100, 0), cell(67, 100, 0), 70.0)
	}

	/** A way of blocks over nothing, [width] wide: [legs] of [leg] blocks along +x and +z by turns, one block up on [every] of them after the first six. */
	private fun rises(width: Int, legs: Int, leg: Int, every: Int): Course {
		val grid = WalkGrid()
		val feet = HashMap<Pair<Int, Int>, Int>()
		var x = 0
		var z = 0
		var y = 100
		var end = 0L
		for (step in 0 until legs * leg) {
			if (step > 6 && step % every == 0) y++
			for (a in 0 until width) for (b in 0 until width) if (feet.putIfAbsent(x + a to z + b, y) == null) grid.set(x + a, y - 1, z + b)
			end = cell(x, feet.getValue(x to z), z)
			if (step / leg % 2 == 0) x++ else z++
		}
		return Course("$width wide, one up every $every", grid, cell(0, 100, 0), end, (legs * leg).toDouble())
	}

	/** [first] stairs down along +x, a landing and [second] stairs down along +z, all [width] wide, with ground [below] blocks under the landing all around. */
	private fun stairway(width: Int, first: Int, second: Int, below: Int): Course {
		val top = 140
		val landing = top - first
		val grid = WalkGrid()
		for (x in -16..first + width + 14) for (z in -14..width + second + 18) when {
			z in 0 until width && x < first -> if (x < 0) grid.set(x, top, z) else grid.set(x, top - x, z, WalkGrid.STAIRS[1])
			x < first || x >= first + width || z < 0 -> grid.set(x, landing - below, z)
			z < width -> grid.set(x, landing, z)
			z < width + second -> grid.set(x, landing - (z - width), z, WalkGrid.STAIRS[3])
			else -> grid.set(x, landing - second, z)
		}
		return Course("stairs $width wide, $first and $second down, $below over the ground", grid, cell(-14, top + 1, width / 2), cell(first + width / 2, landing - second + 1, width + second + 12), 0.0)
	}

	private fun beside(path: WalkPath, x: Double, z: Double): Double = (1 until path.waypoints.size).minOf { index ->
		val ax = path.pointX(index - 1)
		val az = path.pointZ(index - 1)
		val dx = path.pointX(index) - ax
		val dz = path.pointZ(index) - az
		val share = (((x - ax) * dx + (z - az) * dz) / (dx * dx + dz * dz).coerceAtLeast(1.0E-9)).coerceIn(0.0, 1.0)
		hypot(ax + dx * share - x, az + dz * share - z)
	}

	private companion object {
		val SPEEDS = listOf(0.1, 0.2, 0.3, 0.4, 0.5)
		const val AUTOSTEP = 1.2
		const val VANILLA_STEP = 0.6
	}
}
