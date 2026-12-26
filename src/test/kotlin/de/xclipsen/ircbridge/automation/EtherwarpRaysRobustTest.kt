package de.xclipsen.ircbridge.automation

import net.minecraft.core.BlockPos
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [EtherwarpRays.hitsRobustly]: the check the bot runs on an etherwarp aim it turned to before the landing (from the
 * expected landing, which a transmission misses by up to half a block) before keeping it.
 */
class EtherwarpRaysRobustTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val solid = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "stone",
	)
	private val target = BlockPos.asLong(0, 64, 6)

	/** One block in the air, six blocks ahead and below the eye. */
	private val world = WarpCells { x, y, z -> if (BlockPos.asLong(x, y, z) == target) solid else air }
	private val eyeY = 65.0 + EtherwarpRays.SNEAK_EYE_HEIGHT

	@Test
	fun `an aim that hits exactly but on the block's edge is not robust`() {
		// Aimed at the top face's centre from the expected landing: robust there.
		val aim = EtherwarpRays.rotationTo(0.5, eyeY, 0.5, 0.5, 65.0, 6.5)
		assertTrue(EtherwarpRays.hitsRobustly(world, 0.5, eyeY, 0.5, aim[0], aim[1], target, RANGE))
		// The real landing 0.48 to the side: the same rotation still hits the block, 0.02 from its edge, but a rotation
		// a few centimetres off there misses it.
		val look = EtherwarpRays.look(aim[0], aim[1])
		assertEquals(target, EtherwarpRays.etherwarpTarget(world, 0.98, eyeY, 0.5, look[0], look[1], look[2], RANGE))
		assertFalse(EtherwarpRays.hitsRobustly(world, 0.98, eyeY, 0.5, aim[0], aim[1], target, RANGE))
		// A fresh aim from there is robust again.
		val fresh = assertNotNull(EtherwarpRays.aimAt(world, 0.98, eyeY, 0.5, target, RANGE))
		assertTrue(EtherwarpRays.hitsRobustly(world, 0.98, eyeY, 0.5, fresh[0], fresh[1], target, RANGE))
	}

	@Test
	fun `a rotation that misses the block is not robust either`() {
		val aim = EtherwarpRays.rotationTo(0.5, eyeY, 0.5, 1.5, 65.0, 6.5)
		assertFalse(EtherwarpRays.hitsRobustly(world, 0.5, eyeY, 0.5, aim[0], aim[1], target, RANGE))
	}

	@Test
	fun `a floor block the quick look calls too flat has no robust aim`() {
		// Rough ground with holes and steps, seen from eyes at all heights over it.
		val random = Random(7)
		val ground = Array(64) { IntArray(64) { 64 + if (random.nextInt(4) == 0) random.nextInt(-1, 2) else 0 } }
		val rough = WarpCells { x, y, z -> if (y <= ground[x and 63][z and 63]) solid else air }
		var flat = 0
		var aims = 0
		repeat(3_000) {
			val eyeX = 32.0 + random.nextDouble()
			val eyeZ = 32.0 + random.nextDouble()
			val eyeY = 66.0 + EtherwarpRays.SNEAK_EYE_HEIGHT + random.nextInt(4)
			val x = random.nextInt(64)
			val z = random.nextInt(64)
			val block = BlockPos.asLong(x, ground[x][z], z)
			val aim = EtherwarpRays.aimAt(rough, eyeX, eyeY, eyeZ, block, RANGE)?.takeIf { EtherwarpRays.hitsRobustly(rough, eyeX, eyeY, eyeZ, it[0], it[1], block, RANGE) }
			if (aim != null) aims++
			if (!EtherwarpRays.grazes(rough, eyeX, eyeY, eyeZ, block)) return@repeat
			flat++
			assertNull(aim, "$x,$z from $eyeX,$eyeY,$eyeZ")
		}
		assertTrue(flat > 300 && aims > 300, "$flat too flat, $aims aims")
	}

	private companion object {
		const val RANGE = 57.0
	}
}
