package de.xclipsen.testmod

import de.xclipsen.ircbridge.automation.EtherwarpRays
import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.phys.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals

/** The simulated server's etherwarp at a block edge: past it like the bot expects, or into the block like Hypixel does. */
class AotvEdgeTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private class World(private val solid: Set<BlockPos>) : BlockGetter {
		override fun getBlockEntity(pos: BlockPos): BlockEntity? = null
		override fun getBlockState(pos: BlockPos): BlockState = (if (pos.immutable() in solid) Blocks.STONE else Blocks.AIR).defaultBlockState()
		override fun getFluidState(pos: BlockPos): FluidState = getBlockState(pos).fluidState
		override fun getHeight() = 384
		override fun getMinY() = -64
	}

	/** The click Hypixel refused twice (EtherwarpGrazingTest, beside the post): the post, the target, and a click in the open. */
	private fun hit(yaw: Float, pitch: Float, edgeMiss: (() -> Boolean)?): BlockPos? {
		val post = BlockPos(-663, 117, -82)
		val target = BlockPos(-670, 113, -76)
		val eye = Vec3(-662.5, 117.0 + EtherwarpRays.SNEAK_EYE_HEIGHT, -82.5)
		val look = EtherwarpRays.look(yaw, pitch)
		val end = eye.add(Vec3(look[0], look[1], look[2]).scale(61.0))
		return (AotvSimulation.traceEtherwarp(World(setOf(post, target)), eye, end, edgeMiss) { true } as? AotvSimulation.EtherwarpResult.Target)?.hit
	}

	@Test
	fun `a line along the post goes past it or into it`() {
		var asked = 0
		val target = BlockPos(-670, 113, -76)
		assertEquals(target, hit(45.0f, 22.475168f, null))
		assertEquals(target, hit(45.0f, 22.475168f) { asked++; false })
		assertEquals(1, asked)
		assertEquals(BlockPos(-663, 117, -82), hit(45.0f, 22.475168f) { true })
		// Half a degree to the free side: no edge, nothing to ask.
		assertEquals(target, hit(45.5f, 22.475168f) { error("no edge here") })
	}

	private fun axis(x: Double, y: Double, z: Double, touch: Double, strays: (Int) -> Boolean = { true }) = AotvSimulation.nextAxis(x, y, z, touch, strays)

	@Test
	fun `the nearest plane comes first`() {
		assertEquals(0, axis(0.1, 0.2, 0.3, 0.001))
		assertEquals(1, axis(0.2, 0.1, 0.3, 0.001))
		assertEquals(2, axis(0.3, 0.2, 0.1, 0.001))
	}

	@Test
	fun `switched off an edge is passed like the bot does it, x before y before z`() {
		assertEquals(0, axis(0.1, 0.1, 0.1, 0.0))
		assertEquals(1, axis(0.2, 0.1, 0.1, 0.0))
	}

	@Test
	fun `at an edge the ray may take the other cell`() {
		assertEquals(2, axis(0.1, 0.5, 0.1, 0.001))
		assertEquals(0, axis(0.1005, 0.5, 0.1, 0.001))
		assertEquals(0, axis(0.1, 0.5, 0.1, 0.001) { false })
		// Asked for the cell beside the usual one only.
		assertEquals(0, axis(0.1, 0.1, 0.5, 0.001) { it != 1 })
	}
}
