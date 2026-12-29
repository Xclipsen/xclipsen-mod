package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Walks along and off edges with a vanilla-like body ([WalkBody]): the walk never leaves the ground where the path does not drop. */
class WalkLedgeTest {
	/** A winding ledge at y 100 over a pit seven deep. */
	private fun ledge(random: Random): WalkGrid {
		val grid = WalkGrid(60).box(-12, 92, -12, 12, 92, 12)
		var x = 0
		var z = 0
		repeat(26) {
			val wide = random.nextInt(2)
			grid.box(x, 99, z, x + wide, 99, z + wide)
			when (random.nextInt(4)) {
				0 -> x++
				1 -> x--
				2 -> z++
				else -> z--
			}
			x = x.coerceIn(-9, 9)
			z = z.coerceIn(-9, 9)
		}
		return grid
	}

	@Test
	fun `from half over an edge every walk stays on the ledge`() {
		for (speed in listOf(0.1, 0.25, 0.35)) {
			val random = Random(7)
			var runs = 0
			var arrived = 0
			repeat(100) {
				val grid = ledge(random)
				val stands = ArrayList<IntArray>()
				for (x in -10..10) for (z in -10..10) if (WalkCells.standable(grid, x, 100, z)) stands += intArrayOf(x, z)
				repeat(20) trial@{
					val (cx, cz) = stands[random.nextInt(stands.size)]
					val (gx, gz) = stands[random.nextInt(stands.size)]
					val direction = random.nextInt(4)
					val over = 0.55 + random.nextDouble() * 0.2
					val yaw = random.nextFloat() * 360.0f
					if (WalkCells.standable(grid, cx + WalkCells.DIRECTIONS_X[direction], 100, cz + WalkCells.DIRECTIONS_Z[direction])) return@trial
					if (abs(gx - cx) + abs(gz - cz) < 3) return@trial
					val body = WalkBody(grid, cx + 0.5 + WalkCells.DIRECTIONS_X[direction] * over, 100.0, cz + 0.5 + WalkCells.DIRECTIONS_Z[direction] * over, speed)
					body.yaw = yaw
					val outcome = walk(grid, body, BlockPos.asLong(gx, 100, gz)) ?: return@trial
					runs++
					assertTrue(outcome.deepest < 0.7, "fell ${outcome.deepest} from cell $cx,$cz direction $direction over $over yaw $yaw to $gx,$gz at speed $speed")
					if (outcome.arrived) arrived++
				}
			}
			assertTrue(runs > 300, "only $runs walks")
			// A walk held at an edge for good is the walker's stall handling; it must stay the exception.
			assertTrue(arrived >= runs * 0.99, "arrived $arrived of $runs at speed $speed")
		}
	}

	@Test
	fun `a slide that is to stay on the ground stays there`() {
		// Around the edge of a floor, slow enough that the last hundredth of a block decides.
		val grid = WalkGrid(60).box(-4, 99, -4, 0, 99, 0)
		val random = Random(5)
		var stays = 0
		repeat(20_000) {
			val body = WalkBody(grid, 1.3 - random.nextDouble() * 0.06, 100.0, 1.3 - random.nextDouble() * 0.06, 0.4)
			body.vx = (random.nextDouble() - 0.5) * 0.05
			body.vz = (random.nextDouble() - 0.5) * 0.05
			val ahead = WalkMotion(grid).also {
				it.place(body.x, body.y, body.z)
				it.vx = body.vx
				it.vz = body.vz
				it.speed = body.speed
			}
			if (WalkEdges.slide(grid, ahead, body.y, null) != WalkEdges.Rest.STAYS) return@repeat
			stays++
			val at = "%.4f,%.4f".format(body.x, body.z)
			repeat(20) { body.tick(0, 0, jump = false, sprint = false, sneak = false) }
			assertTrue(body.y > 99.9, "slid off from $at")
		}
		assertTrue(stays > 5_000, "only $stays stay")
	}

	@Test
	fun `feet that hang on by a hair are held until they stand still`() {
		// A one wide ledge, the slide out of a warp's landing: sneak stops the body right at the edge.
		val grid = WalkGrid(60).box(-12, 92, -12, 12, 92, 12).box(-3, 99, 0, 3, 99, 0)
		val random = Random(3)
		repeat(2_000) { index ->
			val body = WalkBody(grid, 0.5, 100.0, 1.1 + random.nextDouble() * 0.1, 0.4)
			body.vx = (random.nextDouble() - 0.5) * 0.3
			body.vz = 0.1 + random.nextDouble() * 0.2
			// Walking the feet press onto the ground, a warp sets them down at rest: that tick they are not on it for the game.
			body.vy = if (index % 2 == 0) -0.0784 else 0.0
			val steering = WalkSteering(grid)
			val input = WalkSteering.Body()
			val stand = WalkFollower.Steer().also { steer -> steer.targetX = 0.5 }
			repeat(40) {
				body.read(input, Float.NaN, WalkPhysics.VANILLA)
				steering.update(stand, input, release = true)
				body.tick(0, 0, jump = false, sprint = false, sneak = steering.sneak)
			}
			assertTrue(body.y > 99.9, "off the ledge at ${body.x},${body.z}")
		}
	}

	@Test
	fun `a run around the end of a wall counts on no sprint after it ran into it`() {
		// Dwarven Mines at -170.3,141,-26.5: the keys press the body aside against the wall it runs along, which ends the sprint, and the next
		// step is to take it past the wall's end over a hole. Counted with the sprint it got around the corner onto the ground there, but the
		// real one hung on the wall by a tenth of a block and went into the hole.
		val grid = WalkGrid(60).box(-12, 86, -12, 12, 86, 12).box(-2, 99, -9, 1, 99, -1).box(1, 99, 0, 3, 104, 0).box(2, 99, 1, 3, 104, 9)
			.box(0, 98, 0, 0, 98, 0).box(1, 99, 1, 1, 99, 1).box(1, 98, 2, 1, 98, 2).box(1, 97, 3, 1, 97, 8)
		val physics = WalkPhysics(speed = 0.4, stepHeight = 1.2)
		val random = Random(29)
		var pressed = 0
		repeat(4_000) {
			val body = WalkBody(grid, 0.45 + random.nextDouble() * 0.2, 100.0, -0.4 + random.nextDouble() * 0.35, 0.4)
			body.stepHeight = physics.stepHeight
			body.vx = 0.1 + random.nextDouble() * 0.15
			body.vy = -0.0784
			body.vz = 0.3 + random.nextDouble() * 0.2
			body.yaw = -random.nextInt(35).toFloat()
			body.sprinting = true
			val at = "%.3f,%.3f moving %.3f,%.3f view %.0f".format(body.x, body.z, body.vx, body.vz, body.yaw)
			val outcome = walk(grid, body, BlockPos.asLong(1, 98, 7), maxTicks = 60, planned = physics) { _, _ -> if (body.stopsSprint) pressed++ } ?: return@repeat
			assertTrue(outcome.deepest < 2.5, "fell ${outcome.deepest} from $at")
		}
		assertTrue(pressed > 500, "only $pressed ticks against the wall")
	}

	/** Torrhus Canyon at -667.7,113,258: a floor, a ledge one block wide and a block lower along its edge, and a pit behind that. */
	private val torrhus = WalkGrid(60).box(-9, 92, -9, 9, 92, 9).box(-9, 99, -9, 9, 99, 0).box(-9, 98, 1, 9, 98, 1)

	private fun alongTorrhus(): WalkFollower {
		val search = WalkSearch(torrhus, WalkGrid.cell(-8, 100, 0), WalkGrid.cell(8, 100, 0))
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		return WalkFollower(torrhus, WalkPath.smooth(torrhus, assertNotNull(search.partialPath())))
	}

	/** 30 ticks of steps from around the edge of the floor of [torrhus] towards the pit; the talisman's step height goes [after] ticks of sneaking. */
	private fun stepsOff(way: WalkFollower, random: Random, after: Int): Pair<WalkBody, String> {
		val body = WalkBody(torrhus, 0.5, 100.0, 0.2 + random.nextDouble(), listOf(0.4, 0.5)[random.nextInt(2)])
		body.vz = random.nextDouble() * 0.14
		body.vy = -0.0784
		val steering = WalkSteering(torrhus)
		val input = WalkSteering.Body()
		val steer = WalkFollower.Steer().also { steer ->
			steer.targetX = 0.5 + (random.nextDouble() - 0.5) * 6.0
			steer.targetZ = 4.0
			steer.way = way
		}
		val at = "%.3f moving %.3f to %.2f at speed %.1f".format(body.z, body.vz, steer.targetX, body.speed)
		var sneaked = 0
		repeat(30) {
			body.stepHeight = if (sneaked < after) 1.2 else WalkPhysics.VANILLA_STEP_HEIGHT
			body.read(input, Float.NaN, WalkPhysics(speed = body.speed))
			steering.update(steer, input)
			sneaked = if (steering.sneak) sneaked + 1 else 0
			body.tick(steering.forward, steering.left, steering.jump, steering.sprint, steering.sneak)
		}
		return body to at
	}

	@Test
	fun `a sneak that begins at an edge does not slide over the ledge a block below it`() {
		// The body crouches a tick after the key, and a step height of more than a block lets it go down where a sneak holds it otherwise.
		// Sneak and forward key in the same tick took it over the ledge as well, eight blocks down.
		val random = Random(17)
		val way = alongTorrhus()
		repeat(4_000) {
			val (body, at) = stepsOff(way, random, after = 2)
			assertTrue(body.deepestFall < 1.1, "fell ${body.deepestFall} from $at")
		}
	}

	@Test
	fun `a step height that stays while sneaking keeps no feet at an edge for good`() {
		val random = Random(23)
		val way = alongTorrhus()
		repeat(500) {
			val (body, at) = stepsOff(way, random, after = 30)
			assertTrue(body.y < 99.5, "stands at ${body.z} from $at")
		}
	}

	@Test
	fun `a slide across a shaft one block wide is not stopped over it by a sneak`() {
		// Golemforge at 27.4,74.5,-270.2: past the edge of a slab the slide still comes down on the ledge across the shaft, half a block
		// lower. The way leads along the shaft, a step that way goes into it, and the sneak held the feet right over it. With a corner of the
		// body still on the slab it holds them there as before.
		val grid = WalkGrid(60).box(-3, 99, -8, 0, 99, 8).box(2, 99, -8, 6, 99, 8, WalkGrid.SLAB)
		val random = Random(11)
		var across = 0
		repeat(4_000) {
			val speed = listOf(0.4, 0.5)[random.nextInt(2)]
			val body = WalkBody(grid, 1.15 + random.nextDouble() * 0.45, 100.0, random.nextDouble() - 0.5, speed)
			body.vx = 0.05 + random.nextDouble() * 0.12
			body.vz = (random.nextDouble() - 0.5) * 0.1
			body.vy = -0.0784
			body.yaw = random.nextInt(40) - 20.0f
			val slide = WalkMotion(grid).also {
				it.place(body.x, body.y, body.z)
				it.vx = body.vx
				it.vy = body.vy
				it.vz = body.vz
				it.speed = speed
			}
			if (WalkEdges.slide(grid, slide, 100.0, null) != WalkEdges.Rest.STAYS) return@repeat
			across++
			val from = "${body.x} ${body.z} at ${body.vx} ${body.vz}, view ${body.yaw}"
			val steering = WalkSteering(grid)
			val input = WalkSteering.Body()
			val steer = WalkFollower.Steer().also { steer ->
				steer.targetX = 0.5
				steer.targetZ = 4.5
				steer.sprint = true
			}
			repeat(20) {
				body.read(input, body.yaw, WalkPhysics(speed = speed))
				steering.update(steer, input)
				body.tick(steering.forward, steering.left, steering.jump, steering.sprint, steering.sneak)
			}
			assertTrue(body.y > 99.4, "from $from down to ${body.y}")
		}
		assertTrue(across > 300, "only $across")
	}

	@Test
	fun `sneak holds a body a warp set down half a block over a slab`() {
		BlockWorld.boot()
		val world = BlockWorld().set(0, 99, 0, Blocks.STONE_SLAB.defaultBlockState())
		for (sneak in listOf(true, false)) {
			val real = BlockBody(world, 0.5, 100.0, 0.5, 0.4)
			val ahead = WalkMotion(world.cells).also { it.place(0.5, 100.0, 0.5) }
			ahead.speed = 0.4
			repeat(12) { tick ->
				val push = TravelKeys.keyPush(0.0f, 1, 0, TravelKeys.keyInputScale(1, 0, sneak && tick > 0, 0.3))
				real.tick(1, 0, false, false, sneak)
				ahead.tick(push[0], push[1], false, 0.0f, sneak)
				assertEquals(real.z, ahead.z, 1.0E-3, "sneak $sneak tick $tick")
			}
			assertEquals(sneak, real.y > 99.4, "sneak $sneak at ${real.y}")
		}
	}

	@Test
	fun `a body a warp holds at an edge creeps into nothing beside it`() {
		val grid = WalkGrid(90).box(-12, 99, -6, 6, 99, 0).box(-12, 98, 1, 6, 98, 8)
		grid.set(-3, 100, 0, WarpBlockInfo(WarpBlocks.HARMFUL, TransmissionFlags.PASSABLE, DoubleArray(0), "cactus"))
		val physics = WalkPhysics(stepHeight = 1.2, speed = 0.4)
		val search = WalkSearch(grid, BlockPos.asLong(1, 100, 0), BlockPos.asLong(-8, 99, 3), physics = physics)
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		val path = WalkPath.smooth(grid, assertNotNull(search.partialPath()))
		for (view in 0 until 360 step 30) for (start in 0..20 step 2) for (side in listOf(0.5, 0.9, 1.2)) {
			val body = WalkBody(grid, 0.5 - start * 0.1, 100.0, side, 0.4)
			body.stepHeight = physics.stepHeight
			body.yaw = view.toFloat()
			val follower = WalkFollower(grid, path, physics = physics)
			val steering = WalkSteering(grid)
			val input = WalkSteering.Body()
			input.sneaks = true
			for (tick in 1..60) {
				val steer = follower.update(body.x, body.y, body.z, body.vx, body.vz, body.onGround, body.friction)
				if (steer.arrived) break
				body.read(input, body.yaw, physics)
				steering.update(steer, input, aims = true)
				body.tick(steering.forward, steering.left, steering.jump, steering.sprint, sneak = true)
				assertTrue(body.y > 100.5 || body.x - 0.3 >= -2.0 || body.x + 0.3 <= -3.0 || body.z - 0.3 >= 1.0 || body.z + 0.3 <= 0.0, "view $view from $start, $side: in it at ${body.x} ${body.z} in tick $tick")
			}
		}
	}

	@Test
	fun `a body that sneaks to a warp's click brakes in front of a cactus beside the edge that holds it`() {
		// Critter Safari at -131.7,94,32.3: the run comes down a slope beside the cactus, sneaks, and the edge turns its slide along itself.
		// The look-ahead still had the talisman's step, which carries over that edge.
		val grid = WalkGrid(90).box(-12, 99, -6, 6, 99, 0).box(-12, 98, 1, 6, 98, 8)
		grid.set(-3, 100, 0, WarpBlockInfo(WarpBlocks.HARMFUL, TransmissionFlags.PASSABLE, DoubleArray(0), "cactus"))
		val physics = WalkPhysics(stepHeight = 1.2, speed = 0.4)
		for (view in 0 until 360 step 15) for (start in 0..6) for (side in listOf(0.6, 0.8, 1.0, 1.2)) for (along in listOf(0.15, 0.2, 0.25, 0.3)) {
			val body = WalkBody(grid, -1.1 + start * 0.1, 100.0, side, 0.4)
			body.yaw = view.toFloat()
			body.vx = -along
			body.vz = 0.3
			body.onGround = true
			val steering = WalkSteering(grid)
			val input = WalkSteering.Body()
			input.sneaks = true
			val steer = WalkFollower.Steer().also { it.brake = true }
			for (tick in 1..20) {
				// The server takes the talisman's step away a moment after the key.
				body.stepHeight = if (tick <= 1) 1.2 else 0.6
				body.read(input, body.yaw, physics)
				steering.update(steer, input, aims = true)
				body.tick(steering.forward, steering.left, steering.jump, steering.sprint, sneak = true)
				assertFalse(body.y > 99.5 && body.x - 0.3 < -2.0 && body.z - 0.3 < 1.0, "view $view from $start, $side, $along along: in it at ${body.x} ${body.z} in tick $tick")
			}
		}
	}

	@Test
	fun `between a fire and an edge the keys go up rather than through the fire`() {
		// The way turns past the corner of the fire, the ground ends a block beside it: a full step there touches one or goes over the other.
		val fire = WarpBlockInfo(WarpBlocks.HARMFUL, TransmissionFlags.PASSABLE, DoubleArray(0), "fire")
		val grid = WalkGrid(90).box(-8, 99, -1, 8, 99, 6).set(0, 100, 0, fire)
		val random = Random(5)
		var clear = 0
		repeat(1_000) {
			val body = WalkBody(grid, -1.2 + random.nextDouble() * 0.6, 100.0, -0.25 + random.nextDouble() * 0.5, listOf(0.4, 0.5)[random.nextInt(2)])
			body.vx = 0.3 + random.nextDouble() * 0.3
			body.vz = -0.2 - random.nextDouble() * 0.3
			body.yaw = -90.0f - random.nextInt(40)
			val steer = WalkFollower.Steer().also { steer ->
				steer.targetX = 4.5
				steer.targetZ = -0.5
				steer.sprint = true
			}
			val physics = WalkPhysics(speed = body.speed)
			val input = WalkSteering.Body().also { body.read(it, Float.NaN, physics) }
			val slide = WalkBody(grid, body.x, 100.0, body.z, body.speed).also { it.vx = body.vx; it.vz = body.vz }
			slide.onGround = true
			var burns = false
			if (WalkEdges.slide(grid, slide, 100.0, null) { burns = burns || it } != WalkEdges.Rest.STAYS || burns) return@repeat
			clear++
			val steering = WalkSteering(grid)
			steering.update(steer, input)
			val from = "${body.x} ${body.z} at ${body.vx} ${body.vz}"
			body.tick(steering.forward, steering.left, steering.jump, steering.sprint, steering.sneak)
			assertFalse(body.cameThrough { x, _, z -> x > -0.3 && x < 1.3 && z > -0.3 && z < 1.3 }, "from $from with ${steering.forward} ${steering.left}")
		}
		assertTrue(clear > 300, "only $clear")
	}

	@Test
	fun `soul sand and honey slow the look ahead as they do the body`() {
		// Off stone onto the lower block and on over it, then without the keys: beside a lava corner a slide longer than the real one looks harmless.
		BlockWorld.boot()
		for (block in listOf(Blocks.SOUL_SAND, Blocks.HONEY_BLOCK)) for (speed in listOf(0.1, 0.4, 0.5)) {
			val world = BlockWorld().box(0, 99, 0, 0, 99, 2, Blocks.STONE.defaultBlockState()).box(0, 99, 3, 0, 99, 14, block.defaultBlockState())
			val real = BlockBody(world, 0.5, 100.0, 0.5, speed)
			val ahead = WalkMotion(world.cells).also { it.place(0.5, 100.0, 0.5) }
			ahead.speed = speed
			repeat(60) { tick ->
				val keys = if (real.z < 6.0) 1 else 0
				val push = TravelKeys.keyPush(0.0f, keys, 0, TravelKeys.keyInputScale(keys, 0, sneaking = false, 0.3))
				real.tick(keys, 0, false, false, false)
				ahead.tick(push[0], push[1])
				assertEquals(real.z, ahead.z, 1.0E-3, "$block at speed $speed, tick $tick")
				assertEquals(real.y, ahead.y, 1.0E-3, "$block at speed $speed, tick $tick")
			}
		}
	}

	@Test
	fun `a step up past the corner of lava counts from the height before it`() {
		// As on Crimson's soul sand: looked ahead the move rose onto the step over the lava, with the camera a little on it fell short of the step and went through.
		val lava = WarpBlockInfo(WarpBlocks.HARMFUL, TransmissionFlags.PASSABLE, DoubleArray(0), "lava")
		val grid = WalkGrid(90).box(-3, 99, -3, 3, 99, 3).box(-3, 100, -3, 3, 100, -1).set(1, 100, 0, lava)
		for (across in listOf(-0.15, -0.05)) {
			val body = WalkBody(grid, 0.6, 100.0, 0.4, 0.1).also { it.vx = 0.3; it.vz = across }
			body.stepHeight = 1.2
			body.onGround = true
			var burns = false
			body.tick(0.0, 0.0)
			assertEquals(if (across < -0.1) 101.0 else 100.0, body.y, 1.0E-9)
			WalkEdges.slide(grid, body, 100.0, null) { burns = burns || it }
			assertTrue(burns, "$across")
		}
	}

	@Test
	fun `over an edge soul sand below slows only from the next tick on`() {
		// As in the client on Crimson: off the last block at 0.97 the body slid 0.53 on, not 0.21, over the soul sand into the lava beside it.
		BlockWorld.boot()
		val world = BlockWorld().box(0, 99, 0, 0, 99, 2, Blocks.STONE.defaultBlockState()).box(0, 99, 3, 0, 99, 6, Blocks.SOUL_SAND.defaultBlockState())
		val real = BlockBody(world, 0.5, 100.0, 2.35, 0.4)
		val ahead = WalkMotion(world.cells).also { it.place(0.5, 100.0, 2.35) }
		repeat(2) {
			real.tick(0, 0, false, false, false)
			ahead.tick(0.0, 0.0)
		}
		real.vz = 0.97
		ahead.vz = 0.97
		for (slide in listOf(0.97, 0.53, 0.116)) {
			val from = real.z
			real.tick(0, 0, false, false, false)
			ahead.tick(0.0, 0.0)
			assertEquals(slide, real.z - from, 1.0E-3)
			assertEquals(real.z, ahead.z, 1.0E-9)
		}
	}

	@Test
	fun `the keys of a flight stay down only where they keep the feet on the landing`() {
		// A warp ends on a two wide ledge or up to two blocks over it, the camera anywhere, W and the sprint still down from before.
		val grid = WalkGrid(60).box(-12, 92, -12, 12, 92, 30).box(0, 99, 0, 1, 99, 20)
		for (speed in listOf(0.1, 0.25, 0.4)) for (over in 0..2) {
			val physics = WalkPhysics(speed = speed)
			val search = WalkSearch(grid, BlockPos.asLong(0, 100, 1), BlockPos.asLong(0, 100, 18), physics = physics)
			assertEquals(WalkSearch.Status.FOUND, search.runAll())
			val follower = WalkFollower(grid, WalkPath.smooth(grid, assertNotNull(search.partialPath())), physics = physics)
			val steering = WalkSteering(grid).also { it.takeOver(1, sprint = true) }
			var falls = 0
			for (yaw in 0 until 360 step 10) {
				val body = WalkBody(grid, 0.5, 100.0 + over, 1.5, speed)
				body.yaw = yaw.toFloat()
				val input = WalkSteering.Body().also { body.read(it, Float.NaN, physics) }
				val holds = steering.landsOn(body.x, body.y, body.z, follower, input, sneaks = false)
				assertTrue(holds || yaw != 0, "lets go of the keys along the way at speed $speed, $over over the floor")
				body.tick(1, 0, jump = false, sprint = true, sneak = false)
				repeat(40) { body.tick(0, 0, jump = false, sprint = false, sneak = false) }
				if (body.deepestFall < over + 0.1) continue
				falls++
				assertFalse(holds, "fell ${body.deepestFall} at speed $speed, $over over the floor, camera at $yaw")
			}
			assertTrue(falls > 0 || speed < 0.4, "no camera leads off the ledge at speed $speed, $over over the floor")
		}
	}

	@Test
	fun `a winding ledge through lava is never the end of the walk`() {
		// Every full tap of a key slides on past the edge here, so in front of lava the body has to creep, not go to and fro.
		for (speed in listOf(0.1, 0.25, 0.4, 0.5)) {
			val random = Random(11)
			var runs = 0
			var ticks = 0
			var stalls = 0
			repeat(60) {
				val grid = ledge(random)
				for (x in -14..14) for (z in -14..14) if (grid.info(x, 99, z) === WalkGrid.AIR) grid.set(x, 99, z, WalkGrid.LAVA)
				val stands = ArrayList<IntArray>()
				for (x in -10..10) for (z in -10..10) if (WalkCells.standable(grid, x, 100, z)) stands += intArrayOf(x, z)
				repeat(10) trial@{
					val (cx, cz) = stands[random.nextInt(stands.size)]
					val (gx, gz) = stands[random.nextInt(stands.size)]
					if (abs(gx - cx) + abs(gz - cz) < 3) return@trial
					val body = WalkBody(grid, cx + 0.2 + random.nextDouble() * 0.6, 100.0, cz + 0.2 + random.nextDouble() * 0.6, speed)
					body.yaw = random.nextFloat() * 360.0f
					val outcome = walk(grid, body, BlockPos.asLong(gx, 100, gz)) ?: return@trial
					runs++
					ticks += outcome.ticks
					stalls += outcome.stalls
					assertTrue(outcome.deepest < 0.1, "into the lava from $cx,$cz to $gx,$gz at speed $speed")
					assertTrue(outcome.arrived, "stands for ever at ${outcome.at}, from $cx,$cz to $gx,$gz at speed $speed")
				}
			}
			assertTrue(runs > 200, "only $runs walks")
			assertTrue(ticks < runs * 25, "$ticks ticks for $runs walks at speed $speed")
			// Feet that wait at an edge before they creep on are no stall ([WalkRescue]), also at Speed 100.
			assertTrue(stalls <= runs / 100, "$stalls stalls on $runs walks at speed $speed")
		}
	}

	@Test
	fun `a drop onto a one wide landing never carries on into the hole behind it`() {
		for (speed in listOf(0.1, 0.2, 0.25, 0.35)) for (runUp in listOf(1, 3, 8)) {
			val grid = WalkGrid(60).box(-12, 92, -12, 20, 92, 20).box(-10, 99, -1, 0, 99, 1).box(1, 98, -1, 1, 98, 9)
			val body = WalkBody(grid, 0.5 - runUp, 100.0, 0.5, speed)
			body.yaw = -90.0f
			val outcome = assertNotNull(walk(grid, body, BlockPos.asLong(1, 99, 8)))
			assertTrue(outcome.deepest < 1.1, "fell ${outcome.deepest} at speed $speed after $runUp blocks")
			assertTrue(outcome.arrived, "stuck at ${outcome.at} at speed $speed after $runUp blocks")
		}
	}

	@Test
	fun `a run ends on a single block a step below the shore`() {
		// The slide ends anywhere along the edge, half over it too: from there the feet are to go on down to the block, not back and to and fro.
		for (around in listOf(WalkGrid.WATER, WalkGrid.LAVA)) {
			val grid = WalkGrid(60).box(-30, 90, -30, 12, 97, 30).box(-30, 98, -30, -1, 99, 30)
			for (x in 0..12) for (z in -30..30) grid.set(x, 98, z, around)
			grid.set(0, 98, 0)
			for (speed in listOf(0.1, 0.3, 0.4, 0.5)) for (along in 0..11) for (beside in -10..10 step 2) {
				val body = WalkBody(grid, -14.5 + along * 0.1, 100.0, beside + 0.5, speed)
				body.stepHeight = 1.2
				body.yaw = -90.0f
				val outcome = assertNotNull(walk(grid, body, BlockPos.asLong(0, 99, 0), 300, WalkPhysics(stepHeight = 1.2, speed = speed)))
				val run = "in ${around.name} at speed $speed from $along, $beside"
				assertTrue(outcome.arrived && outcome.deepest < 1.1, "$run: ${outcome.at}, fell ${outcome.deepest}")
				assertEquals(0, outcome.stalls, run)
			}
		}
	}

	@Test
	fun `stairs of single blocks are run down`() {
		// Two deep each, along x, open ground at their foot: no need to creep down them.
		val grid = WalkGrid(60).box(-10, 99, -2, 0, 99, 2)
		for (step in 1..6) grid.box(step * 2 - 1, 99 - step, -2, step * 2, 99 - step, 2)
		grid.box(13, 92, -2, 40, 92, 2)
		for (speed in listOf(0.1, 0.2, 0.35)) {
			val body = WalkBody(grid, -5.5, 100.0, 0.5, speed)
			body.yaw = -90.0f
			val outcome = assertNotNull(walk(grid, body, BlockPos.asLong(30, 93, 0)))
			assertTrue(outcome.arrived, "stuck at ${outcome.at}")
			assertTrue(outcome.deepest <= 3.0, "fell ${outcome.deepest}")
			assertTrue(outcome.ticks < 36 / (speed * 2.16) * 1.6 + 25, "${outcome.ticks} ticks, ${outcome.sneaked} sneaked at speed $speed")
		}
	}

	@Test
	fun `a camera still turning 150 degrees at the start pushes nobody off a one wide ledge`() {
		for (speed in listOf(0.1, 0.25, 0.35)) for (turn in -180..180 step 30) for (over in listOf(0.0, 0.25, 0.7)) {
			val grid = WalkGrid(60).box(-12, 92, -12, 20, 92, 20).box(0, 99, 0, 14, 99, 0)
			val body = WalkBody(grid, 0.5, 100.0, 0.5 + over, speed)
			body.yaw = -90.0f + turn
			val outcome = assertNotNull(walk(grid, body, BlockPos.asLong(12, 100, 0)))
			assertTrue(outcome.deepest < 0.1, "fell ${outcome.deepest} at speed $speed, turn $turn, $over off the middle")
			assertTrue(outcome.arrived, "stuck at ${outcome.at} at speed $speed, turn $turn, $over off the middle")
		}
	}

	@Test
	fun `a run off a block it brushed at a corner stays on the ledge below it`() {
		// Crimson Isle, from -728, 126, -812 to -718, 130, -801: heights over nothing, the way comes from the south and ends on the 1.
		val rows = listOf(
			"00000005555", "00000005555", "00000005555", "00000125555", "00000125555", "00000224555",
			"00000223455", "00000122234", "00000122223", "00000122222", "00000112222", "00000111222",
		)
		val grid = WalkGrid(40)
		for ((z, row) in rows.withIndex()) for ((x, height) in row.withIndex()) if (height > '0') grid.box(x, 95, z, x, 97 + height.digitToInt(), z)
		for (at in 0..40) for (yaw in listOf(145.0f, 149.0f, 153.0f)) {
			// Up on the corner of the block at 7, 100, 6 for a tick, and past it already.
			val body = WalkBody(grid, 6.1 + at * 0.004, 101.0, 7.02 + at % 5 * 0.02, 0.4)
			body.stepHeight = 1.2
			body.yaw = yaw
			body.vx = -0.37
			body.vz = -0.37
			body.onGround = true
			val outcome = assertNotNull(walk(grid, body, BlockPos.asLong(5, 99, 3), 200, WalkPhysics(stepHeight = 1.2, speed = 0.4), BlockPos.asLong(7, 100, 8)))
			assertTrue(outcome.arrived && outcome.deepest < 3.0, "from $at at $yaw: ${outcome.at}, fell ${outcome.deepest}")
		}
	}

	@Test
	fun `rows with gaps between their cocoa pods are run over`() {
		val grid = WalkGrid(60)
		for (x in -10..50) grid.box(x, 90, -10, x, 99, 40, if (x.mod(3) == 0) WalkGrid.STONE else if (x.mod(3) == 1) WalkGrid.COCOA_WEST else WalkGrid.COCOA_EAST)
		for (speed in listOf(0.1, 0.2, 0.3, 0.4, 0.5)) for ((x, z) in listOf(40 to 1, 40 to 14, 30 to 30, 14 to 38, 3 to 38)) for (at in 0..2) {
			val body = WalkBody(grid, 0.5 + at * 0.2, 100.0, 0.5, speed)
			body.stepHeight = 1.2
			val goal = BlockPos.asLong(x - x.mod(3), 100, z)
			val outcome = assertNotNull(walk(grid, body, goal, 900, WalkPhysics(stepHeight = 1.2, speed = speed)))
			assertTrue(outcome.arrived && outcome.deepest < 1.0, "to $x,$z from $at at $speed: ${outcome.at}, fell ${outcome.deepest}")
		}
	}

	@Test
	fun `on open ground and wide ledges nobody sneaks`() {
		val grid = WalkGrid.floor()
		for (speed in listOf(0.1, 0.35)) {
			val body = WalkBody(grid, 0.5, 100.0, 0.5, speed)
			body.yaw = 60.0f
			val outcome = assertNotNull(walk(grid, body, BlockPos.asLong(25, 100, 9)))
			assertTrue(outcome.arrived)
			assertEquals(0, outcome.sneaked, "at speed $speed")
		}
	}

	// ── The edge itself ─────────────────────────────────────────────────

	@Test
	fun `the body stands as long as a corner of it has ground within a step`() {
		val grid = WalkGrid(60).box(0, 99, 0, 0, 99, 0).set(3, 98, 0, WalkGrid.SLAB).set(4, 98, 0)
		assertTrue(WalkEdges.supported(grid, 1.2, 100.0, 0.5))
		assertFalse(WalkEdges.centred(grid, 1.2, 100.0, 0.5))
		assertFalse(WalkEdges.supported(grid, 1.35, 100.0, 0.5))
		// A slab top half a block down is a step, a full block down is not.
		assertTrue(WalkEdges.supported(grid, 3.5, 99.0, 0.5))
		assertFalse(WalkEdges.staysOn(grid, 0.5, 100.0, 0.5, 2.0, 0.0))
		assertTrue(WalkEdges.staysOn(grid, 0.5, 100.0, 0.5, 0.7, 0.0))
	}

	@Test
	fun `standing half over an edge is the cell the body hangs on`() {
		val grid = WalkGrid(60).box(0, 99, 0, 0, 99, 0)
		assertEquals(BlockPos.asLong(0, 100, 0), WalkCells.standingCell(grid, 1.2, 100.0, 0.5))
		assertNull(WalkCells.standingCell(grid, 1.4, 100.0, 0.5))
		// A lower floor beside the edge is nearer, but the block on top carries the body.
		val step = WalkGrid(60).box(-2, 99, -2, 2, 99, 0).box(-2, 98, 1, 2, 98, 3)
		assertEquals(BlockPos.asLong(0, 100, 0), WalkCells.standingCell(step, 0.5, 100.0, 1.2))
	}

	// ── Falls ───────────────────────────────────────────────────────────

	@Test
	fun `a fall counts from the last ground to its landing`() {
		val falls = WalkFalls()
		assertFalse(falls.update(0.0, 100.0, 0.0, true, 4.5))
		assertFalse(falls.update(1.0, 97.0, 0.0, false, 4.5))
		assertEquals(3.0, falls.depth, 1e-9)
		assertTrue(falls.update(2.0, 95.2, 0.0, true, 4.5))
		assertEquals(4.8, falls.depth, 1e-9)
		assertEquals(100.0, falls.fromY, 1e-9)
		// Counted once; the next one starts where it landed. A drop within the planned depth is none.
		assertFalse(falls.update(2.5, 95.2, 0.0, true, 4.5))
		assertFalse(falls.update(3.5, 93.2, 0.0, true, 4.5))
		// A teleport in between: no fall from where the feet were before.
		assertFalse(falls.update(40.0, 60.0, 0.0, false, 4.5))
		assertFalse(falls.update(40.0, 59.0, 0.0, true, 4.5))
		assertEquals(1.0, falls.depth, 1e-9)
	}

	@Test
	fun `a jump right after a step down is no fall`() {
		val falls = WalkFalls()
		falls.update(0.0, 106.0, 0.0, true, 4.5)
		falls.update(0.0, 104.4, 0.0, false, 4.5)
		assertEquals(1.6, falls.depthAt(103.9), 1e-9)
		falls.update(0.0, 104.0, 0.0, true, 4.5)
		// Still that of the step, which has landed; the feet are on their way up from there.
		assertEquals(2.0, falls.depth, 1e-9)
		assertTrue(falls.depthAt(104.82) < 0.0)
	}

	@Test
	fun `a fall that starts in the air where a warp ended counts from there`() {
		val falls = WalkFalls()
		assertFalse(falls.update(0.0, 100.0, 0.0, true, 4.5))
		falls.reset()
		assertFalse(falls.update(9.0, 102.0, 0.0, false, 4.5))
		var y = 102.0
		repeat(4) {
			y -= 2.0
			assertFalse(falls.update(9.0, y, 0.0, false, 4.5))
		}
		assertEquals(8.0, falls.depth, 1e-9)
		assertTrue(falls.update(9.0, 93.0, 0.0, true, 4.5))
		assertEquals(102.0, falls.fromY, 1e-9)
	}

	@Test
	fun `only a fall that hurts badly, a harmful one or a second one with damage stops the run`() {
		fun reason(blocks: Double, physics: WalkPhysics = WalkPhysics.VANILLA, harmful: Boolean = false, sinceLast: Long = -1L) =
			WalkFalls.stopReason(blocks, physics.fallDamage(blocks), harmful, sinceLast)
		assertNull(reason(4.8))
		assertNull(reason(8.0, sinceLast = WalkFalls.AGAIN_TICKS))
		assertNotNull(reason(12.0))
		assertNotNull(reason(4.8, harmful = true))
		assertNotNull(reason(4.8, sinceLast = 200))
		// With the boots neither the depth nor a second one matters, only what is under the feet.
		val boots = WalkPhysics(featherFalling = 10)
		assertNull(reason(30.0, boots, sinceLast = 200))
		assertNotNull(reason(30.0, boots, harmful = true))
	}

	@Test
	fun `a second fall soon after the first stops the run, also on the next trip`() {
		val falls = WalkFalls()
		fun fallAndLand(tick: Long): String? {
			falls.reset()
			falls.update(0.0, 100.0, 0.0, true, 4.5)
			assertNull(falls.stopReason(falls.update(1.0, 97.0, 0.0, false, 4.5), harmful = false, WalkPhysics.VANILLA, tick - 1))
			return falls.stopReason(falls.update(2.0, 95.0, 0.0, true, 4.5), harmful = false, WalkPhysics.VANILLA, tick)
		}
		assertNull(fallAndLand(1_000))
		assertNotNull(fallAndLand(1_000 + WalkFalls.AGAIN_TICKS - 1))
		assertNull(fallAndLand(1_000 + 3 * WalkFalls.AGAIN_TICKS))
		// Over something harmful it stops still in the air, once deeper than a step down a slope.
		falls.update(0.0, 100.0, 0.0, true, 4.5)
		assertNull(falls.stopReason(falls.update(1.0, 98.0, 0.0, false, 4.5), harmful = true, WalkPhysics.VANILLA, 9_000))
		assertNotNull(falls.stopReason(falls.update(1.0, 96.0, 0.0, false, 4.5), harmful = true, WalkPhysics.VANILLA, 9_001))
	}
}
