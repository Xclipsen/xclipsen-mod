package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkGrid
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap
import net.minecraft.core.BlockPos
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Blocks and ore for the vein tests: a hand-made [WalkGrid] or a vein from the test resources ([load]). */
internal class VeinWorld(val cells: WarpCells) : VeinMap.Ores {
	private val kinds = Long2ByteOpenHashMap()

	/** Standing cell and crosshair block of a loaded vein. */
	var cell = 0L
		private set
	var ore = 0L
		private set

	override fun kindAt(x: Int, y: Int, z: Int): Byte = kinds.get(BlockPos.asLong(x, y, z))

	fun put(pos: Long, kind: Byte) {
		kinds.put(pos, kind)
	}

	/** Mithril in the box, solid in the grid too. */
	fun mithril(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int): VeinWorld {
		(cells as WalkGrid).box(x0, y0, z0, x1, y1, z1)
		for (x in x0..x1) for (y in y0..y1) for (z in z0..z1) put(BlockPos.asLong(x, y, z), VeinMap.MITHRIL)
		return this
	}

	/** Plans to the end for the crosshair block [ore] from the standing cell [cell]. */
	fun plan(cell: Long, ore: Long, steps: Boolean = true, budget: Int = 1000): Plan {
		val map = VeinMap(ore)
		val planner = VeinLinePlanner(map, cells, this, cell, steps)
		var ticks = 1
		while (planner.run(budget) == VeinLinePlanner.Status.RUNNING) ticks++
		return Plan(map, planner, ticks)
	}

	class Plan(val map: VeinMap, val planner: VeinLinePlanner, val ticks: Int) {
		val line: VeinLine
			get() {
				assertEquals(VeinLinePlanner.Status.FOUND, planner.status)
				return assertNotNull(planner.line)
			}
		val share: Double get() = line.reached.toDouble() / map.size
	}

	companion object {
		/** A vein cut from cached terrain (`src/test/resources/veins`): block classes run-length encoded along x, then z, then y. */
		fun load(name: String): VeinWorld {
			val lines = checkNotNull(VeinWorld::class.java.getResource("/veins/$name.txt")) { name }.readText().lines().filter(String::isNotEmpty)
			fun numbers(key: String) = lines.first { it.startsWith("$key ") }.split(' ').drop(1).map(String::toInt)
			val (x0, y0, z0) = numbers("origin")
			val depth = numbers("size")[2]
			val grid = WalkGrid(bottom = y0)
			val world = VeinWorld(grid)
			val infos = HashMap<Char, WarpBlockInfo>()
			val ores = HashMap<Char, Byte>()
			for (line in lines) {
				if (!line.startsWith("block ")) continue
				val parts = line.split(' ')
				infos[parts[1][0]] = info(parts[2], parts[3].toDouble())
				ores[parts[1][0]] = when (parts.getOrNull(4)) {
					"mithril" -> VeinMap.MITHRIL
					"light_blue" -> VeinMap.LIGHT_BLUE
					"titanium" -> VeinMap.TITANIUM
					else -> VeinMap.NONE
				}
			}
			var row = 0
			for (line in lines.drop(lines.indexOf("rows") + 1)) {
				val times = if ("x " in line) line.substringBefore("x ").toInt() else 1
				repeat(times) {
					var x = x0
					for (run in RUN.findAll(line.substringAfter("x "))) {
						val block = run.groupValues[2][0]
						repeat(run.groupValues[1].toIntOrNull() ?: 1) {
							grid.set(x, y0 + row / depth, z0 + row % depth, infos.getValue(block))
							world.put(BlockPos.asLong(x, y0 + row / depth, z0 + row % depth), ores.getValue(block))
							x++
						}
					}
					row++
				}
			}
			world.cell = numbers("cell").let { BlockPos.asLong(it[0], it[1], it[2]) }
			world.ore = numbers("ore").let { BlockPos.asLong(it[0], it[1], it[2]) }
			return world
		}

		private fun info(classes: String, top: Double): WarpBlockInfo {
			var flags = 0
			for (name in classes.split('+')) flags = flags or when (name) {
				"passable" -> WarpBlocks.PASSABLE
				"support" -> WarpBlocks.SUPPORT
				"tall" -> WarpBlocks.TALL
				"water" -> WarpBlocks.WATER
				"harmful" -> WarpBlocks.HARMFUL
				"unknown" -> WarpBlocks.UNKNOWN
				else -> 0
			}
			return WarpBlockInfo(flags, TransmissionFlags.PASSABLE, if (top > 0.0) doubleArrayOf(0.0, 0.0, 0.0, 1.0, top, 1.0) else DoubleArray(0))
		}

		private val RUN = Regex("(\\d*)(\\D)")
	}
}
