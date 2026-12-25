package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the walk may count on in water and lava, measured with the game's physics ([LiquidBody]). */
class LiquidBodyTest {
	/** Floor with its top at y 100 and a pool [depth] deep in it from x 0 to [width]; the far shore's top is [bank]. */
	private fun pool(depth: Int, liquid: WarpBlockInfo = Liquids.WATER, width: Int = 400, bank: Int = 100): WalkGrid {
		val grid = WalkGrid(80).box(-40, 90, -3, width + 20, 99, 3)
		grid.box(0, 100 - depth, -3, width - 1, 99, 3, liquid)
		if (bank > 100) grid.box(width, 100, -3, width + 20, bank - 1, 3)
		return grid
	}

	private fun body(grid: WalkGrid, x: Double, y: Double, speed: Double = 0.4, step: Double = 1.2, jump: Double = 0.42, depthStrider: Int = 0) =
		LiquidBody(grid, x, y, 0.5, speed, stepHeight = step, jumpSpeed = jump, depthStrider = depthStrider).apply { yaw = -90f }

	/** Space while the liquid over the feet is deeper than what a jump from the ground starts in. */
	private fun LiquidBody.floats(): Boolean = maxOf(waterHeight, lavaHeight) > 0.4

	private fun steady(body: LiquidBody, keys: LiquidBody.() -> Unit): Double {
		repeat(80) { body.keys() }
		val from = body.x
		repeat(20) { body.keys() }
		return (body.x - from) / 20
	}

	/** Ticks until the body stands on the far shore at [shore], or -1. */
	private fun LiquidBody.crosses(shore: Int, ticks: Int = 300, keys: LiquidBody.() -> Unit): Int {
		for (tick in 1..ticks) {
			keys()
			if (x > shore + 0.3 && onGround) return tick
		}
		return -1
	}

	private fun LiquidBody.swim() {
		pitch = if (!swimming) 25f else ((1.05 - waterHeight) * 60).coerceIn(-30.0, 35.0).toFloat()
		tick(forward = 1, sprint = true)
	}

	@Test
	fun `Speed does nothing in water without Depth Strider`() {
		for (speed in listOf(0.1, 0.4, 0.5)) {
			assertEquals(0.098, steady(body(pool(1), 2.5, 99.0, speed)) { tick(forward = 1) }, 1e-3)
			assertEquals(0.196, steady(body(pool(5), 2.5, 98.0, speed)) { swim() }, 2e-3)
		}
		assertEquals(0.863, steady(body(pool(1), 2.5, 99.0, depthStrider = 3)) { tick(forward = 1) }, 1e-3)
		assertEquals(0.039, steady(body(pool(5, Liquids.LAVA), 2.5, 98.0)) { tick(forward = 1, jump = floats()) }, 2e-3)
	}

	@Test
	fun `space held floats with the eyes out, also while sneaking for a warp`() {
		val body = body(pool(5), 5.5, 95.0)
		repeat(60) { body.tick(jump = body.floats()) }
		repeat(12) {
			body.tick(jump = body.floats(), sneak = true)
			assertTrue(body.waterHeight < 1.27, "water ${body.waterHeight} over the feet after $it ticks")
		}
	}

	@Test
	fun `a flush shore lets the body out of any depth, one block more never`() {
		for (liquid in listOf(Liquids.WATER, Liquids.LAVA)) for (depth in 1..4) for (step in listOf(0.6, 1.2)) {
			val from = 100.0 - depth
			assertTrue(body(pool(depth, liquid, 6), 4.0, from, step = step).crosses(6) { tick(forward = 1, jump = floats()) } in 1..160, "$depth deep, step $step")
			assertEquals(-1, body(pool(depth, liquid, 6, bank = 101), 4.0, from, step = step, jump = 0.92).crosses(6) { tick(forward = 1, jump = floats()) })
		}
	}

	@Test
	fun `one deep is waded out with Autostep and no key`() {
		assertTrue(body(pool(1, width = 6), 4.0, 99.0).crosses(6) { tick(forward = 1) } in 1..40)
		assertEquals(-1, body(pool(1, width = 6), 4.0, 99.0, step = 0.6).crosses(6) { tick(forward = 1) })
	}

	@Test
	fun `space still held on the shore throws the body up, released in time it does not`() {
		fun highest(keys: LiquidBody.() -> Unit): Double {
			val body = body(pool(1, width = 6), 5.0, 99.0, jump = 0.92)
			var top = 0.0
			repeat(60) {
				body.keys()
				top = maxOf(top, body.y - 100)
			}
			return top
		}
		assertTrue(highest { tick(forward = 1, jump = true) } > 4.0)
		assertTrue(highest { tick(forward = 1, jump = floats()) } < 1.3)
	}

	@Test
	fun `a long way is swum faster than floated`() {
		val floated = body(pool(4, width = 24), 0.5, 98.6).crosses(24) { tick(forward = 1, jump = floats()) }
		val swum = body(pool(4, width = 24), 0.5, 98.6).crosses(24) { if (x < 22.4) swim() else tick(forward = 1, jump = floats()) }
		assertTrue(floated in 200..260, "floated $floated")
		assertTrue(swum in 120..165, "swum $swum")
	}

	@Test
	fun `no fall into water counts as a deep one`() {
		for (height in listOf(5, 30, 60)) for (depth in 1..4) {
			val body = body(pool(depth), 5.5, 100.0 + height)
			repeat(120) { body.tick(jump = body.floats()) }
			assertTrue(body.landedFall < 3.0, "$height into $depth deep: ${body.landedFall}")
		}
	}

	@Test
	fun `one block of deep lava costs three hits to swim out of`() {
		val body = body(pool(5, Liquids.LAVA), 1.3, 99.2).apply { yaw = 90f }
		for (tick in 1..100) {
			body.tick(forward = 1, jump = body.floats())
			if (body.onGround && !body.inLava) break
		}
		assertTrue(body.onGround)
		assertTrue(body.lavaTicks in 24..33, "${body.lavaTicks} ticks in lava")
	}

	@Test
	fun `a run off the edge at Speed 400 lands far out in the lava`() {
		val body = body(pool(5, Liquids.LAVA), -15.5, 100.0).apply { onGround = true }
		while (!body.inLava) body.tick(forward = 1, sprint = true)
		assertTrue(body.x > 3.0, "in lava at ${body.x}")
	}

	@Test
	fun `sneak with Autostep does not hold at the edge of lava one deep`() {
		fun fallsIn(depth: Int, step: Double): Boolean {
			val body = body(pool(depth, Liquids.LAVA), -2.0, 100.0, step = step).apply { onGround = true }
			repeat(60) { body.tick(forward = 1, sneak = true) }
			return body.inLava
		}
		assertTrue(fallsIn(1, 1.2))
		assertFalse(fallsIn(1, 0.6))
		assertFalse(fallsIn(2, 1.2))
	}
}
