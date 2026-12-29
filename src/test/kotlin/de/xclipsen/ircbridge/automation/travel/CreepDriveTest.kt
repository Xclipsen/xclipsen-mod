package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import java.util.SplittableRandom
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [CreepDrive]: onto one spot of a cell, by taps of the keys that alone go farther than it is away. */
class CreepDriveTest {
	private class Run(val drive: CreepDrive, val body: WalkBody, val ticks: Int) {
		val off: Double get() = hypot(0.5 - body.x, 0.5 - body.z)
	}

	/** Creeps from ([x], [z]) to the middle of the cell (0, 100, 0). */
	private fun creep(cells: WarpCells, x: Double, z: Double, speed: Double, yaw: Float = 0.0f, isEnough: (Double, Double, Double) -> Boolean = { _, _, _ -> false }): Run {
		val body = WalkBody(cells, x, 100.0, z, speed)
		body.yaw = yaw
		val drive = CreepDrive(cells, 0.5, 0.5, 10.0f, WalkPhysics(speed = speed), 0.3, isEnough)
		var ticks = 0
		while (!drive.isDone && !drive.hasFailed) {
			drive.press(body.x, body.y, body.z, body.vx, body.vy, body.vz, body.yaw, body.onGround, body.friction)
			body.turn(drive.yaw, 18.0)
			body.tick(drive.forward, drive.left, drive.jump, drive.sprint, drive.sneak)
			ticks++
		}
		return Run(drive, body, ticks)
	}

	@Test
	fun `onto the middle of its cell at every speed`() {
		val grid = WalkGrid.floor(x0 = -3, x1 = 3, z0 = -3, z1 = 3)
		val random = SplittableRandom(1)
		for (speed in listOf(0.1, 0.2, 0.3, 0.4, 0.5)) {
			val runs = List(200) { creep(grid, random.nextDouble(0.1, 0.9), random.nextDouble(0.1, 0.9), speed, random.nextDouble(-180.0, 180.0).toFloat()) }
			assertTrue(runs.all { it.drive.isDone && it.off <= CreepDrive.CLOSE + 0.01 }, "speed $speed: " + runs.filter { !it.drive.isDone || it.off > CreepDrive.CLOSE + 0.01 }.take(3).joinToString { "${it.drive.failure} ${it.off}" })
			assertTrue(runs.map { it.ticks }.sorted()[100] <= 30 && runs.maxOf { it.ticks } <= 60, "speed $speed: ${runs.map { it.ticks }.sorted()}")
		}
	}

	@Test
	fun `never off a pillar, nor into the wall beside it`() {
		val pillar = WalkGrid.floor(x0 = 0, x1 = 0, z0 = 0, z1 = 0)
		val corner = WalkGrid.floor(x0 = -3, x1 = 3, z0 = -3, z1 = 3).box(1, 100, -3, 1, 102, 3).box(-3, 100, 1, 3, 102, 1)
		val random = SplittableRandom(2)
		for (speed in listOf(0.1, 0.4, 0.5)) repeat(100) {
			for (grid in listOf(pillar, corner)) {
				val run = creep(grid, random.nextDouble(0.1, 0.65), random.nextDouble(0.1, 0.65), speed)
				assertTrue(run.drive.isDone && run.off <= CreepDrive.CLOSE + 0.01, "speed $speed: ${run.drive.failure} ${run.off}")
				assertEquals(100.0, run.body.y)
				assertEquals(0.0, run.body.deepestFall)
			}
		}
	}

	@Test
	fun `no step where what it is for can be done already, nor more than it takes`() {
		val grid = WalkGrid.floor(x0 = -3, x1 = 3, z0 = -3, z1 = 3)
		val there = creep(grid, 0.7, 0.7, 0.4) { _, _, _ -> true }
		assertTrue(there.drive.isDone && there.ticks <= 3 && abs(there.body.x - 0.7) < 1.0E-9)
		// It stops as soon as that is so.
		val left = creep(grid, 0.9, 0.5, 0.1) { x, _, _ -> x < 0.75 }
		assertTrue(left.drive.isDone && left.off > 0.1, "${left.off}")
	}
}
