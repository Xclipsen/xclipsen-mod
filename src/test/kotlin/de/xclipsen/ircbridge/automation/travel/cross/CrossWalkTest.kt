package de.xclipsen.ircbridge.automation.travel.cross

import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.RandomAccessFile
import java.util.function.Function
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The offline crossings on a small made-up island: they still know everything the walker reads from the game. */
class CrossWalkTest {
	@TempDir
	lateinit var folder: File

	/** A floor of stone, 128 by 64, with two flights of stairs up to a higher half. */
	private fun island() {
		val names = listOf("void", "air", "stone", "oak_stairs[facing=east]")
		RandomAccessFile(File(folder, "test.bin"), "rw").use { file ->
			for (y in 0 until HEIGHT) for (z in 0 until DEPTH) for (x in 0 until WIDTH) {
				val top = FLOOR + (x - STAIRS).coerceIn(0, STEPS)
				val state = if (y < top) 2 else if (y == top && x in STAIRS until STAIRS + STEPS) 3 else 1
				file.write(state)
				file.write(0)
			}
		}
		File(folder, "test.json").writeText("""{"x0":0,"y0":60,"z0":0,"shape":[$HEIGHT,$DEPTH,$WIDTH],"names":[${names.joinToString(",") { "\"$it\"" }}]}""")
		File(folder, "pads.csv").writeText("island,kind,block,leads_to,x1,x2,y1,y2,z1,z2,source\n")
	}

	private fun walk(profile: String): List<String> {
		@Suppress("UNCHECKED_CAST")
		val worker = CrossLoader(javaClass.classLoader).loadClass(CrossWorker::class.java.name).getConstructor().newInstance() as Function<String, String>
		val up = 60 + FLOOR + STEPS
		val job = "folder=$folder\tterrain=test\tisland=test\tdimension=overworld\tpads=$folder/pads.csv\tid=1a\tprofile=$profile\tseed=1\t" +
			"places=8,${60 + FLOOR},20;100,$up,40;10,${60 + FLOOR},50\tlimits=600;600"
		return worker.apply(job).lines()
	}

	@Test
	fun `walks there and back over stairs, the same every time`() {
		island()
		val first = walk("p1")
		val legs = first.filter { it.startsWith("W\t") }.map { it.split('\t') }
		assertEquals(listOf("arrived", "arrived"), legs.map { it[6] }, first.joinToString("\n"))
		assertTrue(legs.all { it[7].toInt() < 200 }, "95 blocks take about 90 ticks at a run: ${legs.map { it[7] }}")
		assertEquals(first, walk("p1"))
	}

	@Test
	fun `warps on the way`() {
		island()
		val legs = walk("p1w").filter { it.startsWith("W\t") }.map { it.split('\t') }
		assertEquals(listOf("arrived", "arrived"), legs.map { it[6] })
		assertTrue(legs.sumOf { it[13].toInt() } > 0, "95 blocks are long enough for a warp")
	}

	private companion object {
		const val WIDTH = 128
		const val DEPTH = 64
		const val HEIGHT = 24
		const val FLOOR = 4
		const val STAIRS = 50
		const val STEPS = 8
	}
}
