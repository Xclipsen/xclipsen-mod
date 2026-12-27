package de.xclipsen.ircbridge.automation

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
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
import net.minecraft.world.level.block.CaveVines
import net.minecraft.world.level.block.CartographyTableBlock
import net.minecraft.world.level.block.ComparatorBlock
import net.minecraft.world.level.block.CraftingTableBlock
import net.minecraft.world.level.block.DoorBlock
import net.minecraft.world.level.block.FenceGateBlock
import net.minecraft.world.level.block.FlowerPotBlock
import net.minecraft.world.level.block.GrindstoneBlock
import net.minecraft.world.level.block.HangingRootsBlock
import net.minecraft.world.level.block.LadderBlock
import net.minecraft.world.level.block.LavaCauldronBlock
import net.minecraft.world.level.block.LeverBlock
import net.minecraft.world.level.block.LoomBlock
import net.minecraft.world.level.block.MagmaBlock
import net.minecraft.world.level.block.MultifaceBlock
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
import net.minecraft.world.level.block.SnowLayerBlock
import net.minecraft.world.level.block.SweetBerryBushBlock
import net.minecraft.world.level.block.TrapDoorBlock
import net.minecraft.world.level.block.TripWireHookBlock
import net.minecraft.world.level.block.TwistingVinesBlock
import net.minecraft.world.level.block.TwistingVinesPlantBlock
import net.minecraft.world.level.block.VineBlock
import net.minecraft.world.level.block.WallBannerBlock
import net.minecraft.world.level.block.WallSkullBlock
import net.minecraft.world.level.block.WebBlock
import net.minecraft.world.level.block.WeepingVinesBlock
import net.minecraft.world.level.block.WeepingVinesPlantBlock
import net.minecraft.world.level.block.WeightedPressurePlateBlock
import net.minecraft.world.level.block.WitherRoseBlock
import net.minecraft.world.level.block.piston.PistonHeadBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.SlabType
import net.minecraft.world.level.block.StairBlock
import net.minecraft.world.level.block.SugarCaneBlock
import net.minecraft.world.level.block.DoublePlantBlock
import net.minecraft.world.level.block.BambooSaplingBlock
import net.minecraft.world.level.block.StainedGlassPaneBlock
import net.minecraft.world.level.block.SlabBlock
import net.minecraft.world.level.block.IronBarsBlock
import net.minecraft.world.level.block.FenceBlock
import net.minecraft.world.level.block.CarpetBlock
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.Level
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import java.util.IdentityHashMap

/**
 * Per-BlockState movement, etherwarp and instant-transmission classification, keyed by a small stable id.
 * Ids are assigned on the client thread (snapshot capture, re-validation); the planner only reads infos by id.
 */
internal object WarpBlocks {
	/** Feet or head may occupy the cell (no or negligible collision, not harmful). */
	const val PASSABLE = 1
	/**
	 * The block can be stood on: it holds a body in the middle of its cell between 0.5 and 1.0 ([WarpBlockInfo.floor]), and
	 * is not harmful. A thin plate at one side (open trapdoor, door, ladder) or a rim (cauldron, composter) holds none.
	 */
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
	/** Hurts or traps a body inside or on it (fire, lit campfires, lava, magma, cactus, berry bushes, cobwebs, powder snow, ...). */
	const val HARMFUL = 128
	/** Unknown or unloaded cell; never stored in a section. */
	const val UNKNOWN = 256
	/**
	 * No collision, but its outline catches the crosshair (sugar cane, tall grass and flowers, bamboo shoots, vines and
	 * the other hanging or wall plants): a left click from a stand inside it hits the plant instead of the bullet or
	 * shulker, and the climbable vines also hold the body.
	 */
	const val SNAG = 512
	/**
	 * A lily pad: passable for walking over it, but a body floating in the water under it cannot rise through it, and
	 * vanilla's lift out of the water over a bank (the body moved up 0.6 must be free) collides with it.
	 */
	const val SWIM_LID = 1024
	/** Lava, still or flowing; always [HARMFUL] as well (fire and cactus are that too, but only lava holds a body). */
	const val LAVA = 2048
	/** Holds a body in it but does not hurt it (cobweb); always [HARMFUL] as well. */
	const val STICKY = 4096
	/** A bubble column: water that throws a body up or pulls it down. */
	const val BUBBLES = 8192
	/** A ladder or vines: a body in it climbs. Scaffolding, which goes by other keys, is left out. */
	const val CLIMB = 16384
	/** An open trapdoor: over a ladder on the same wall it climbs on. */
	const val HATCH = 32768
	const val AIR = PASSABLE or ETHER_PASS
	private const val MAX_IDS = 32_000
	private const val SOLID_FALLBACK_ID = 1
	private val FULL_BOX = doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)

	val UNKNOWN_INFO = WarpBlockInfo(UNKNOWN or CLEARANCE_BLOCK, 0, FULL_BOX, "unknown")
	val AIR_INFO = WarpBlockInfo(AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val SOLID_INFO = WarpBlockInfo(SUPPORT or CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, FULL_BOX, "solid")
	private val ids = IdentityHashMap<BlockState, Int>()

	/** Append-only, replaced on growth; ids published in a section are always present in the array read after it. */
	@Volatile
	private var infos: Array<WarpBlockInfo?> = arrayOfNulls<WarpBlockInfo>(256).also {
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
	fun info(id: Int): WarpBlockInfo = infos.getOrNull(id) ?: UNKNOWN_INFO

	/**
	 * Offline tools only (the planner benchmark's terrain dump), never while a client classifies blocks: registers a
	 * classification read back from a file under a fresh id, so dumped sections can be read through the same id table.
	 */
	fun register(info: WarpBlockInfo): Int {
		if (nextId >= MAX_IDS) return SOLID_FALLBACK_ID
		val id = nextId++
		var table = infos
		if (id >= table.size) table = table.copyOf(table.size * 2)
		table[id] = info
		infos = table
		return id
	}

	fun flags(state: BlockState): Int = info(id(state)).flags

	/**
	 * Client thread only: the name of the block under the crosshair [hit] that a use click would interact with instead
	 * of using the held item (open fence gate, door, button, lever, container, ...), or null.
	 */
	fun useClickTaker(level: Level?, hit: HitResult?): String? {
		if (level == null || hit !is BlockHitResult || hit.type != HitResult.Type.BLOCK) return null
		val info = info(level.getBlockState(hit.blockPos))
		return if (info.flags and NO_TARGET != 0) "${info.name} at ${hit.blockPos.toShortString()}" else null
	}

	fun info(state: BlockState): WarpBlockInfo = info(id(state))

	/**
	 * Plants without collision whose outline catches the crosshair at head height ([SNAG]): sugar cane, tall plants and
	 * bamboo shoots, and the thin hanging or wall plants: vines (climbable; live 18:52 at -628,96,65 the bot stood half
	 * in them, the crosshair on a vine), weeping and twisting vines, cave vines, glow lichen and the other multiface
	 * blocks, hanging roots. Ladders and scaffolding have collision, so they are never a stand's feet or head cell anyway.
	 */
	private fun isSnag(block: net.minecraft.world.level.block.Block): Boolean =
		block is SugarCaneBlock || block is DoublePlantBlock || block is BambooSaplingBlock || isThinPlant(block)

	/** The thin hanging or wall plants of [isSnag] (without sugar cane and the tall plants), see [isSnag]. */
	internal fun isThinPlant(block: net.minecraft.world.level.block.Block): Boolean =
		block is VineBlock || block is WeepingVinesBlock || block is WeepingVinesPlantBlock || block is TwistingVinesBlock ||
			block is TwistingVinesPlantBlock || block is CaveVines || block is MultifaceBlock || block is HangingRootsBlock

	/** The classification itself, without an id; tests look at every state of the game with it. */
	internal fun classify(state: BlockState): WarpBlockInfo {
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
		// Real collision boxes: the 0.6×1.8 body test collides with carpets like the server's noBlockCollision does.
		val boxes = when {
			shape == null -> FULL_BOX
			else -> shape.toAabbs().flatMap { listOf(it.minX, it.minY, it.minZ, it.maxX, it.maxY, it.maxZ) }.toDoubleArray()
		}
		val fluid = state.fluidState
		val danger = fluid.`is`(FluidTags.LAVA) || isHarmful(state)

		var flags = 0
		if (!danger && (empty || top <= 0.2)) flags = flags or PASSABLE
		if (!danger && WarpBlockInfo.floorOf(boxes) >= 0.5 && top <= 1.0) flags = flags or SUPPORT
		if (top > 1.0) flags = flags or TALL
		if (fluid.`is`(FluidTags.WATER)) flags = flags or WATER
		if (fluid.`is`(FluidTags.LAVA)) flags = flags or LAVA
		if (danger) flags = flags or HARMFUL
		if (block is WebBlock) flags = flags or STICKY
		if (isClimbable(block)) flags = flags or CLIMB
		if (block is TrapDoorBlock && state.getValue(TrapDoorBlock.OPEN)) flags = flags or HATCH

		flags = flags or etherFlags(
			thinTarget = isThinTarget(block),
			etherPassable = isEtherPassable(block),
			rayHitNoCollision = isRayHitNoCollision(block),
			alwaysBlocksClearance = block is SkullBlock || block is WallSkullBlock || block is ComparatorBlock ||
				block is RepeaterBlock || block is FlowerPotBlock || block is LadderBlock,
			// Hypixel's ray stops on a single snow layer too, though it has no collision: the player lands on top of it.
			emptyCollision = empty && block !is SnowLayerBlock,
		)
		if (isInteractable(block)) flags = flags or NO_TARGET
		if (flags and PASSABLE != 0 && isSnag(block)) flags = flags or SNAG
		if (state.`is`(Blocks.LILY_PAD)) flags = flags or SWIM_LID
		if (block is BubbleColumnBlock) flags = flags or BUBBLES

		var aotv = 0
		// Transmission cell rules of the sim: carpets count as shapeless, ladders and snow layers as passable.
		val carpet = block is CarpetBlock
		if (carpet || boxes.isEmpty() || block is LadderBlock || block is SnowLayerBlock) aotv = aotv or TransmissionFlags.PASSABLE
		if (isFullCube(boxes)) aotv = aotv or TransmissionFlags.FULL_CUBE
		if (block is SlabBlock && state.getValue(SlabBlock.TYPE) == SlabType.BOTTOM) aotv = aotv or TransmissionFlags.BOTTOM_SLAB
		if (state.`is`(Blocks.CHEST) || state.`is`(Blocks.TRAPPED_CHEST) || state.`is`(Blocks.ENDER_CHEST) ||
			block is SlabBlock || state.`is`(Blocks.END_PORTAL_FRAME) || block is StairBlock
		) {
			aotv = aotv or TransmissionFlags.LANDING_SHAPE
		}
		if (state.`is`(Blocks.GLASS_PANE) || block is StainedGlassPaneBlock) aotv = aotv or TransmissionFlags.PANE
		if (block is IronBarsBlock) aotv = aotv or TransmissionFlags.BARS
		if (block is StairBlock || block is FenceBlock) aotv = aotv or TransmissionFlags.EXACT
		var index = 4
		while (index < boxes.size) {
			if (boxes[index] > 1.0) aotv = aotv or TransmissionFlags.TALL
			index += 6
		}
		return WarpBlockInfo(flags, aotv, boxes, BuiltInRegistries.BLOCK.getKey(block).path, fluid.ownHeight.toDouble(), block.friction.toDouble(), block.speedFactor.toDouble())
	}

	/**
	 * [ETHER_PASS] and [CLEARANCE_BLOCK] from a block's traits: thin targets and ray-hit blocks without collision (vines)
	 * stop the ray without blocking the landing cells above a target, listed pass-through blocks let it through, and
	 * everything else passes exactly when it has no collision (and then does not block a landing either). A snow layer of
	 * any height counts as one with collision (live 2026-12-24 in the Glacite Tunnels: warps past or onto a floor under one
	 * layer ended on top of the snow).
	 */
	internal fun etherFlags(
		thinTarget: Boolean,
		etherPassable: Boolean,
		rayHitNoCollision: Boolean,
		alwaysBlocksClearance: Boolean,
		emptyCollision: Boolean,
	): Int {
		val etherPass = when {
			thinTarget || rayHitNoCollision -> false
			etherPassable -> true
			else -> emptyCollision
		}
		val blocksClearance = when {
			thinTarget || rayHitNoCollision -> false
			alwaysBlocksClearance -> true
			else -> !etherPass
		}
		return (if (etherPass) ETHER_PASS else 0) or (if (blocksClearance) CLEARANCE_BLOCK else 0)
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

	private fun isHarmful(state: BlockState): Boolean {
		val block = state.block
		return block is BaseFireBlock || block is CactusBlock || block is MagmaBlock || block is SweetBerryBushBlock ||
			block is WebBlock || block is PowderSnowBlock || block is WitherRoseBlock || block is LavaCauldronBlock ||
			block is CampfireBlock && state.getValue(CampfireBlock.LIT)
	}

	private fun isClimbable(block: Block): Boolean =
		block is LadderBlock || block is VineBlock || block is WeepingVinesBlock || block is WeepingVinesPlantBlock ||
			block is TwistingVinesBlock || block is TwistingVinesPlantBlock || block is CaveVines

	private fun isThinTarget(block: Block): Boolean =
		block is SignBlock || block is BannerBlock || block is WallBannerBlock || block is TripWireHookBlock ||
			block is PressurePlateBlock || block is WeightedPressurePlateBlock

	/**
	 * No collision, yet Hypixel's etherwarp ray stops on it and lands the player on top (vines, works in game). Hanging
	 * vines above a target are assumed not to block its landing (unverified in game). Glow lichen, cave/weeping/twisting
	 * vines, hanging roots, moss carpets and the like are unverified and keep the plain empty-collision rule.
	 */
	private fun isRayHitNoCollision(block: Block): Boolean = block is VineBlock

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

/**
 * Classification of one block state: movement/etherwarp [flags], transmission [aotv] flags, real collision boxes
 * (empty collision context), their highest [top], the block id [name] for debug output, the liquid's own height in the
 * cell ([fluidHeight]: 0 without one, 8/9 for a source or a falling column, less for flowing liquid; a cell with the same
 * liquid above it is full whatever this says), the [friction] of a floor of it and the share of its speed a body keeps on it
 * ([speedFactor]: 0.4 on soul sand and honey).
 */
internal class WarpBlockInfo(
	val flags: Int, val aotv: Int, val boxes: DoubleArray, val name: String = "?", val fluidHeight: Double = 0.0, val friction: Double = 0.6,
	val speedFactor: Double = 1.0,
) {
	/** Highest collision box top (0 without collision): where feet rest on this block, relative to its cell. */
	val top: Double = run {
		var max = 0.0
		var index = 4
		while (index < boxes.size) {
			if (boxes[index] > max) max = boxes[index]
			index += 6
		}
		max
	}

	/** Lowest collision box bottom, 1 without collision: under a top slab the lower half of the cell is free. */
	val bottom: Double = (1 until boxes.size step 6).minOfOrNull { boxes[it] } ?: 1.0

	/**
	 * Where the feet of a body in the middle of the cell rest on this block, relative to its cell: [top] for nearly all
	 * blocks, lower inside a rim (a hopper's funnel), 0 where the body has nothing under it (an open trapdoor, a ladder).
	 */
	val floor: Double = floorOf(boxes)

	/**
	 * A stair: a floor over the whole cell with a higher part on it that a body in the middle of the cell stands on ([top]).
	 * Elsewhere in the cell the feet may rest lower ([topUnder]).
	 */
	val stepped: Boolean = floor == top && topUnder(0.0, 0.0, 1.0, 1.0, whole = true).let { it > 0.0 && it < top }

	/**
	 * A floor that does not reach over the whole cell (a cocoa pod, a skull, a lantern): it holds a body only where the body is
	 * over it, and between two of them there may be nothing under it ([topUnder]).
	 */
	val narrow: Boolean = floor > 0.0 && topUnder(0.0, 0.0, 1.0, 1.0, whole = true) == 0.0

	/**
	 * Highest collision top under the part [minX]..[maxX], [minZ]..[maxZ] (0..1) of the cell, 0 without any there; with
	 * [whole] only boxes that cover all of that part count.
	 */
	fun topUnder(minX: Double, minZ: Double, maxX: Double, maxZ: Double, whole: Boolean = false): Double =
		topUnder(boxes, minX, minZ, maxX, maxZ, whole)

	companion object {
		/** [floor] of a block with these collision boxes: under the 0.6 wide body in the middle of its cell. */
		fun floorOf(boxes: DoubleArray): Double = topUnder(boxes, 0.2, 0.2, 0.8, 0.8, whole = false)

		private fun topUnder(boxes: DoubleArray, minX: Double, minZ: Double, maxX: Double, maxZ: Double, whole: Boolean): Double {
			var best = 0.0
			var index = 0
			while (index + 5 < boxes.size) {
				val under = if (whole) {
					boxes[index] <= minX && boxes[index + 2] <= minZ && boxes[index + 3] >= maxX && boxes[index + 5] >= maxZ
				} else {
					boxes[index] < maxX && boxes[index + 2] < maxZ && boxes[index + 3] > minX && boxes[index + 5] > minZ
				}
				if (under && boxes[index + 4] > best) best = boxes[index + 4]
				index += 6
			}
			return best
		}
	}
}

/** Instant-transmission traits of a block, mirroring the shizo AotvUtils collision cell. */
internal object TransmissionFlags {
	const val PASSABLE = 1
	const val FULL_CUBE = 2
	const val BOTTOM_SLAB = 4
	const val LANDING_SHAPE = 8
	const val PANE = 16
	const val BARS = 32
	const val EXACT = 64
	const val TALL = 128
}

/** Read-only cell access used by rays and the planner; unknown cells return [WarpBlocks.UNKNOWN_INFO]. */
internal fun interface WarpCells {
	fun info(x: Int, y: Int, z: Int): WarpBlockInfo

	fun flags(x: Int, y: Int, z: Int): Int = info(x, y, z).flags

	/** [flags] for a body that may come down there but is not meant to: a cell closed only to ways ([travel.PadGuard.MARGIN]) is what it is. */
	fun flagsBeside(x: Int, y: Int, z: Int): Int = flags(x, y, z)

	/** False only where that chunk is known to have no lava at all. */
	fun mayHaveLava(chunkX: Int, chunkZ: Int): Boolean = true
}
