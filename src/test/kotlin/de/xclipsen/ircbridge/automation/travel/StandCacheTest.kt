package de.xclipsen.ircbridge.automation.travel

import net.minecraft.world.level.chunk.LevelChunk
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StandCacheTest {
	@AfterTest
	fun clear() = StandCache.clear()

	/** While one is at it nobody looks again, and the plans wait for it: it has to end, whatever goes wrong. */
	@Test
	fun `a look that fails is over`() {
		StandCache.lookUp(0, 0, WalkPhysics.VANILLA) { world(null) }
		waitFor { !StandCache.isLooking }
		assertFalse(StandCache.source(world(arrayOfNulls(WIDTH * WIDTH)), WalkPhysics.VANILLA, null).work() >= StandSource.NEVER, "a plan may look for itself")

		var asked = 0
		StandCache.lookUp(0, 0, WalkPhysics.VANILLA) { asked++; world(null) }
		assertTrue(asked == 0, "it rests before the next one")
		StandCache.clear()
		StandCache.lookUp(0, 0, WalkPhysics.VANILLA) { asked++; world(arrayOfNulls(WIDTH * WIDTH)) }
		assertTrue(asked == 1)
		waitFor { !StandCache.isLooking }
	}

	private fun waitFor(isSo: () -> Boolean) {
		val until = System.nanoTime() + 10_000_000_000L
		while (!isSo()) {
			assertTrue(System.nanoTime() < until, "it never ends")
			Thread.sleep(5)
		}
	}

	/** Without a list of chunks (null) nothing can be read from it. */
	private fun world(chunks: Array<LevelChunk?>?): ChunkCells =
		ChunkCells::class.java.declaredConstructors.first { it.parameterCount == 5 }.apply { isAccessible = true }.newInstance(0, 0, chunks, 0, 255) as ChunkCells

	private companion object {
		const val WIDTH = 33
	}
}
