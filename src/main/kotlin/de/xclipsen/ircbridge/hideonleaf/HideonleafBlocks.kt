package de.xclipsen.ircbridge.hideonleaf

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.EmptyBlockGetter
import net.minecraft.world.level.block.AbstractCauldronBlock
import net.minecraft.world.level.block.AnvilBlock
import net.minecraft.world.level.block.BannerBlock
import net.minecraft.world.level.block.BaseEntityBlock
import net.minecraft.world.level.block.BaseFireBlock
import net.minecraft.world.level.block.BedBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.BubbleColumnBlock
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.CactusBlock
import net.minecraft.world.level.block.CampfireBlock
import net.minecraft.world.level.block.CartographyTableBlock
import net.minecraft.world.level.block.ComparatorBlock
import net.minecraft.world.level.block.CraftingTableBlock
import net.minecraft.world.level.block.DoorBlock
import net.minecraft.world.level.block.FenceGateBlock
import net.minecraft.world.level.block.FlowerPotBlock
import net.minecraft.world.level.block.GrindstoneBlock
import net.minecraft.world.level.block.LadderBlock
import net.minecraft.world.level.block.LeverBlock
import net.minecraft.world.level.block.LoomBlock
import net.minecraft.world.level.block.MagmaBlock
import net.minecraft.world.level.block.NetherWartBlock
import net.minecraft.world.level.block.NoteBlock
import net.minecraft.world.level.block.PowderSnowBlock
import net.minecraft.world.level.block.PressurePlateBlock
import net.minecraft.world.level.block.RedstoneTorchBlock
import net.minecraft.world.level.block.RepeaterBlock
import net.minecraft.world.level.block.SignBlock
import net.minecraft.world.level.block.SkullBlock
import net.minecraft.world.level.block.SmithingTableBlock
import net.minecraft.world.level.block.StonecutterBlock
import net.minecraft.world.level.block.SweetBerryBushBlock
import net.minecraft.world.level.block.TrapDoorBlock
import net.minecraft.world.level.block.TripWireHookBlock
import net.minecraft.world.level.block.WallBannerBlock
import net.minecraft.world.level.block.WallSkullBlock
import net.minecraft.world.level.block.WebBlock
import net.minecraft.world.level.block.WeightedPressurePlateBlock
import net.minecraft.world.level.block.WitherRoseBlock
import net.minecraft.world.level.block.piston.PistonHeadBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.SlabType
import net.minecraft.world.level.block.StairBlock
import net.minecraft.world.level.block.StainedGlassPaneBlock
import net.minecraft.world.level.block.SlabBlock
import net.minecraft.world.level.block.IronBarsBlock
import net.minecraft.world.level.block.FenceBlock
import net.minecraft.world.level.block.CarpetBlock
import net.minecraft.world.level.block.Blocks
import java.util.IdentityHashMap

/**
 * Per-BlockState movement, etherwarp and instant-transmission classification, keyed by a small stable id.
 * Ids are assigned on the client thread (snapshot capture, re-validation); the planner only reads infos by id.
 */
internal object HideonleafBlocks {
	/** Feet or head may occupy the cell (no or negligible collision, not harmful). */
	const val PASSABLE = 1
	/** The block can be stood on (collision top between 0.5 and 1.0, not harmful). */
	const val SUPPORT = 2
	/** The etherwarp ray passes through the block. */
	const val ETHER_PASS = 4
	/** The block blocks the two landing cells above an etherwarp target. */
	const val CLEARANCE_BLOCK = 8
	/** Collision taller than one block (fences, walls): etherwarp lands one cell higher. */
	const val TALL = 16
	/** Clicking it would interact (containers, doors, ...): never used as an etherwarp target. */
	const val NO_TARGET = 32
	const val WATER = 64
	/** Unknown or unloaded cell; never stored in a section. */
	const val UNKNOWN = 256
	const val AIR = PASSABLE or ETHER_PASS
	private const val MAX_IDS = 32_000
	private const val SOLID_FALLBACK_ID = 1
	private val FULL_BOX = doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)

	val UNKNOWN_INFO = HideonleafBlockInfo(UNKNOWN or CLEARANCE_BLOCK, 0, FULL_BOX)
	private val AIR_INFO = HideonleafBlockInfo(AIR, HideonleafAotvFlags.PASSABLE, DoubleArray(0))
	private val SOLID_INFO = HideonleafBlockInfo(SUPPORT or CLEARANCE_BLOCK, HideonleafAotvFlags.FULL_CUBE, FULL_BOX)
	private val ids = IdentityHashMap<BlockState, Int>()

	/** Append-only, replaced on growth; ids published in a section are always present in the array read after it. */
	@Volatile
	private var infos: Array<HideonleafBlockInfo?> = arrayOfNulls<HideonleafBlockInfo>(256).also {
		it[0] = AIR_INFO
		it[SOLID_FALLBACK_ID] = SOLID_INFO
	}
	private var nextId = SOLID_FALLBACK_ID + 1

	/** Client thread only: stable small id of a block state. */
	fun id(state: BlockState): Int {
		if (state.isAir) return 0
		val cached = ids[state]
		if (cached != null) return cached
		if (nextId >= MAX_IDS) return SOLID_FALLBACK_ID
		val id = nextId++
		var table = infos
		if (id >= table.size) table = table.copyOf(table.size * 2)
		table[id] = classify(state)
		infos = table
		ids[state] = id
		return id
	}

	/** Any thread: the classification of an id returned by [id]. */
	fun info(id: Int): HideonleafBlockInfo = infos.getOrNull(id) ?: UNKNOWN_INFO

	fun flags(state: BlockState): Int = info(id(state)).flags

	fun info(state: BlockState): HideonleafBlockInfo = info(id(state))

	private fun classify(state: BlockState): HideonleafBlockInfo {
		val block = state.block
		val shape = try {
			state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
		} catch (_: Exception) {
			null
		}
		val empty = shape?.isEmpty ?: false
		val top = when {
			shape == null -> 1.0
			empty -> 0.0
			else -> shape.max(Direction.Axis.Y)
		}
		val fluid = state.fluidState
		val danger = fluid.`is`(FluidTags.LAVA) || isHarmful(block)

		var flags = 0
		if (!danger && (empty || top <= 0.2)) flags = flags or PASSABLE
		if (!danger && !empty && top >= 0.5 && top <= 1.0) flags = flags or SUPPORT
		if (top > 1.0) flags = flags or TALL
		if (fluid.`is`(FluidTags.WATER)) flags = flags or WATER

		val etherPass = when {
			isThinTarget(block) -> false
			isEtherPassable(block) -> true
			else -> empty
		}
		if (etherPass) flags = flags or ETHER_PASS
		val blocksClearance = when {
			isThinTarget(block) -> false
			block is SkullBlock || block is WallSkullBlock || block is ComparatorBlock || block is RepeaterBlock ||
				block is FlowerPotBlock || block is LadderBlock -> true
			else -> !etherPass
		}
		if (blocksClearance) flags = flags or CLEARANCE_BLOCK
		if (isInteractable(block)) flags = flags or NO_TARGET

		val carpet = block is CarpetBlock
		val boxes = when {
			carpet -> DoubleArray(0)
			shape == null -> FULL_BOX
			else -> shape.toAabbs().flatMap { listOf(it.minX, it.minY, it.minZ, it.maxX, it.maxY, it.maxZ) }.toDoubleArray()
		}
		var aotv = 0
		if (carpet || empty || block in transmissionPassableBlocks) aotv = aotv or HideonleafAotvFlags.PASSABLE
		if (isFullCube(boxes)) aotv = aotv or HideonleafAotvFlags.FULL_CUBE
		if (block is SlabBlock && state.getValue(SlabBlock.TYPE) == SlabType.BOTTOM) aotv = aotv or HideonleafAotvFlags.BOTTOM_SLAB
		if (state.`is`(Blocks.CHEST) || state.`is`(Blocks.TRAPPED_CHEST) || state.`is`(Blocks.ENDER_CHEST) ||
			block is SlabBlock || state.`is`(Blocks.END_PORTAL_FRAME) || block is StairBlock
		) {
			aotv = aotv or HideonleafAotvFlags.LANDING_SHAPE
		}
		if (state.`is`(Blocks.GLASS_PANE) || block is StainedGlassPaneBlock) aotv = aotv or HideonleafAotvFlags.PANE
		if (block is IronBarsBlock) aotv = aotv or HideonleafAotvFlags.BARS
		if (block is StairBlock || block is FenceBlock) aotv = aotv or HideonleafAotvFlags.EXACT
		var index = 4
		while (index < boxes.size) {
			if (boxes[index] > 1.0) aotv = aotv or HideonleafAotvFlags.TALL
			index += 6
		}
		return HideonleafBlockInfo(flags, aotv, boxes)
	}

	private fun isFullCube(boxes: DoubleArray): Boolean {
		var index = 0
		while (index + 5 < boxes.size) {
			if (boxes[index] == 0.0 && boxes[index + 1] == 0.0 && boxes[index + 2] == 0.0 &&
				boxes[index + 3] == 1.0 && boxes[index + 4] == 1.0 && boxes[index + 5] == 1.0
			) {
				return true
			}
			index += 6
		}
		return false
	}

	private val transmissionPassableBlocks: Set<Block> by lazy {
		setOf(
			Blocks.AIR, Blocks.CAVE_AIR, Blocks.VOID_AIR, Blocks.WATER, Blocks.LAVA, Blocks.TALL_GRASS, Blocks.SHORT_GRASS,
			Blocks.FERN, Blocks.LARGE_FERN, Blocks.DANDELION, Blocks.POPPY, Blocks.BLUE_ORCHID, Blocks.ALLIUM,
			Blocks.AZURE_BLUET, Blocks.RED_TULIP, Blocks.ORANGE_TULIP, Blocks.WHITE_TULIP, Blocks.PINK_TULIP,
			Blocks.OXEYE_DAISY, Blocks.CORNFLOWER, Blocks.LILY_OF_THE_VALLEY, Blocks.WITHER_ROSE, Blocks.SUNFLOWER,
			Blocks.TORCH, Blocks.WALL_TORCH, Blocks.REDSTONE_WIRE, Blocks.REDSTONE_TORCH, Blocks.REDSTONE_WALL_TORCH,
			Blocks.SNOW, Blocks.VINE, Blocks.BROWN_MUSHROOM, Blocks.RED_MUSHROOM, Blocks.SUGAR_CANE, Blocks.KELP,
			Blocks.LILY_PAD, Blocks.CARROTS, Blocks.POTATOES, Blocks.WHEAT, Blocks.BEETROOTS, Blocks.SWEET_BERRY_BUSH,
			Blocks.DEAD_BUSH, Blocks.LADDER,
		)
	}

	private fun isHarmful(block: Block): Boolean =
		block is BaseFireBlock || block is CactusBlock || block is MagmaBlock || block is SweetBerryBushBlock ||
			block is WebBlock || block is PowderSnowBlock || block is CampfireBlock || block is WitherRoseBlock

	private fun isThinTarget(block: Block): Boolean =
		block is SignBlock || block is BannerBlock || block is WallBannerBlock || block is TripWireHookBlock ||
			block is PressurePlateBlock || block is WeightedPressurePlateBlock

	private fun isEtherPassable(block: Block): Boolean =
		block is ButtonBlock || block is SkullBlock || block is WallSkullBlock || block is LadderBlock ||
			block is BubbleColumnBlock || block is FlowerPotBlock || block is PistonHeadBlock || block is LeverBlock ||
			block is NetherWartBlock || block is ComparatorBlock || block is RedstoneTorchBlock || block is RepeaterBlock

	private fun isInteractable(block: Block): Boolean =
		block is BaseEntityBlock || block is DoorBlock || block is TrapDoorBlock || block is FenceGateBlock ||
			block is ButtonBlock || block is LeverBlock || block is CraftingTableBlock || block is AnvilBlock ||
			block is BedBlock || block is AbstractCauldronBlock || block is NoteBlock || block is LoomBlock ||
			block is GrindstoneBlock || block is StonecutterBlock || block is CartographyTableBlock ||
			block is SmithingTableBlock || block is RepeaterBlock || block is ComparatorBlock
}

/** Classification of one block state: movement/etherwarp [flags], transmission [aotv] flags and collision boxes. */
internal class HideonleafBlockInfo(val flags: Int, val aotv: Int, val boxes: DoubleArray)

/** Instant-transmission traits of a block, mirroring the shizo AotvUtils collision cell. */
internal object HideonleafAotvFlags {
	const val PASSABLE = 1
	const val FULL_CUBE = 2
	const val BOTTOM_SLAB = 4
	const val LANDING_SHAPE = 8
	const val PANE = 16
	const val BARS = 32
	const val EXACT = 64
	const val TALL = 128
}

/** Read-only cell access used by rays and the planner; unknown cells return [HideonleafBlocks.UNKNOWN_INFO]. */
internal fun interface HideonleafCells {
	fun info(x: Int, y: Int, z: Int): HideonleafBlockInfo

	fun flags(x: Int, y: Int, z: Int): Int = info(x, y, z).flags
}
