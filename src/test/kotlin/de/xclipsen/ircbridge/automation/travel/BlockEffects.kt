package de.xclipsen.ircbridge.automation.travel

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.EmptyBlockGetter
import net.minecraft.world.level.block.BaseFireBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.CactusBlock
import net.minecraft.world.level.block.CampfireBlock
import net.minecraft.world.level.block.EndGatewayBlock
import net.minecraft.world.level.block.EndPortalBlock
import net.minecraft.world.level.block.LavaCauldronBlock
import net.minecraft.world.level.block.MagmaBlock
import net.minecraft.world.level.block.NetherPortalBlock
import net.minecraft.world.level.block.PowderSnowBlock
import net.minecraft.world.level.block.SlimeBlock
import net.minecraft.world.level.block.SweetBerryBushBlock
import net.minecraft.world.level.block.WebBlock
import net.minecraft.world.level.block.WitherRoseBlock
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.VoxelShape

/**
 * What a block does to a body in it or on it, read off the game's code (`entityInside`, `stepOn`, `fallOn` of 26.3):
 * the part of the truth no shape shows. [RULES] names every block class with such a method, so a block a new game version
 * adds fails [WalkBlocksTest] until someone looked at it.
 */
internal class BlockEffects(
	/** Damages a body that touches the block's cell ([shape]: only that part of it), or that stands on it. */
	val hurtsIn: Boolean = false,
	val hurtsOn: Boolean = false,
	/** Takes the body to another world. */
	val leaves: Boolean = false,
	/** Share of the next move that is left, across and down (0: all of it); only with the feet in the block when [feetOnly]. */
	val stuckX: Double = 0.0,
	val stuckY: Double = 0.0,
	val feetOnly: Boolean = false,
	/** Slows a body that walks on it (slime). */
	val slowsOn: Boolean = false,
	val shape: VoxelShape? = null,
) {
	val isPlain: Boolean get() = !hurtsIn && !leaves && stuckX == 0.0

	companion object {
		private val PLAIN = BlockEffects()
		private val HURTS_IN = BlockEffects(hurtsIn = true)
		private val HURTS_ON = BlockEffects(hurtsOn = true)
		private val LEAVES = BlockEffects(leaves = true)
		private val LEAVES_LOW = BlockEffects(leaves = true, shape = Block.column(16.0, 6.0, 12.0))
		private val COBWEB = BlockEffects(stuckX = 0.25, stuckY = 0.05)
		private val BERRIES = BlockEffects(stuckX = 0.8, stuckY = 0.75, hurtsIn = true)
		private val BERRY_SPROUT = BlockEffects(stuckX = 0.8, stuckY = 0.75)
		private val POWDER_SNOW = BlockEffects(stuckX = 0.9, stuckY = 1.5, feetOnly = true, hurtsIn = true)
		private val SLIME = BlockEffects(slowsOn = true)

		fun of(state: BlockState): BlockEffects = when (val block = state.block) {
			is WebBlock -> COBWEB
			is SweetBerryBushBlock -> if (state.getValue(SweetBerryBushBlock.AGE) == 0) BERRY_SPROUT else BERRIES
			is PowderSnowBlock -> POWDER_SNOW
			is BaseFireBlock, is CactusBlock, is WitherRoseBlock, is LavaCauldronBlock -> HURTS_IN
			is CampfireBlock -> if (state.getValue(CampfireBlock.LIT)) HURTS_IN else PLAIN
			is MagmaBlock -> HURTS_ON
			is NetherPortalBlock, is EndGatewayBlock -> LEAVES
			is EndPortalBlock -> LEAVES_LOW
			is SlimeBlock -> SLIME
			else -> if (state.fluidState.`is`(FluidTags.LAVA)) HURTS_IN else if (block is Block) PLAIN else PLAIN
		}

		/** Every block class of the game that overrides one of [METHODS], and what that means for a walking player. */
		val RULES: Map<String, String> = mapOf(
			"BaseFireBlock" to "burns", "BasePressurePlateBlock" to "clicks", "BigDripleafBlock" to "tilts after a moment (server)",
			"BubbleColumnBlock" to "water, lifts or pulls down", "ButtonBlock" to "arrows only", "CactusBlock" to "hurts",
			"CampfireBlock" to "hurts when lit", "CropBlock" to "ravagers only", "DetectorRailBlock" to "minecarts only",
			"EndGatewayBlock" to "leaves", "EndPortalBlock" to "leaves", "EyeblossomBlock" to "bees only", "FrogspawnBlock" to "falling blocks only",
			"HoneyBlock" to "slides down its side slowly", "HopperBlock" to "items only", "LavaCauldronBlock" to "burns inside",
			"LayeredCauldronBlock" to "puts a fire out", "LilyPadBlock" to "boats break it", "NetherPortalBlock" to "leaves",
			"PitcherCropBlock" to "ravagers only", "PowderSnowBlock" to "sinks in, freezes", "SweetBerryBushBlock" to "sticks, hurts from age 1",
			"TripWireBlock" to "clicks", "WebBlock" to "sticks", "WitherRoseBlock" to "withers",
			"TurtleEggBlock" to "breaks", "SlimeBlock" to "slows, bounces", "RedStoneOreBlock" to "glows", "SculkSensorBlock" to "clicks",
			"SculkShriekerBlock" to "shrieks", "MagmaBlock" to "burns unless sneaking", "PointedDripstoneBlock" to "a tip up doubles fall damage",
			"HayBlock" to "less fall damage", "FarmlandBlock" to "a fall of more than half a block may trample it",
		)

		val METHODS = setOf("entityInside", "stepOn", "fallOn")

		/** The classes of [block]'s family that say something of their own about a body, by name. */
		fun overriders(block: Block): Set<String> {
			val found = HashSet<String>()
			var type: Class<*>? = block.javaClass
			while (type != null && type != Block::class.java && type != BlockBehaviour::class.java) {
				if (type.declaredMethods.any { it.name in METHODS && !it.isBridge && !it.isSynthetic }) found += type.simpleName
				type = type.superclass
			}
			return found
		}

		/** The collision shape of a state on its own, as [de.xclipsen.ircbridge.automation.WarpBlocks] reads it. */
		fun shapeOf(state: BlockState): VoxelShape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, CollisionContext.empty())

		fun topOf(shape: VoxelShape): Double = if (shape.isEmpty) 0.0 else shape.max(Direction.Axis.Y)
	}
}
