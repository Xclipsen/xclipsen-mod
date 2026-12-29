package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.LoadedChunks
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.levelgen.structure.BoundingBox
import kotlin.math.abs

/** Where slime and portal blocks are, listed as a pad or not. */
internal fun interface PadBlocks {
	/** Their positions in a 16³ section ([SectionPos] coordinates), or null while the section is not loaded. */
	fun inSection(x: Int, y: Int, z: Int): LongArray?

	companion object {
		private val EMPTY = LongArray(0)

		val NONE = PadBlocks { _, _, _ -> EMPTY }

		/** The loaded [level], client thread only. */
		fun of(level: ClientLevel): PadBlocks = PadBlocks { x, y, z -> LoadedChunks.get(level, x, z)?.let { read(it, x, y, z) } }

		/** Section ([x], [y], [z]) of its [chunk], none without one: one palette check for nearly every section. */
		fun read(chunk: LevelChunk?, x: Int, y: Int, z: Int): LongArray {
			val section = chunk?.sections?.getOrNull(chunk.getSectionIndexFromSectionY(y))
			if (section == null || section.hasOnlyAir() || !section.maybeHas { it.block in PadBlockTypes.all }) return EMPTY
			val found = LongArrayList()
			for (by in 0 until 16) for (bz in 0 until 16) for (bx in 0 until 16) {
				if (section.getBlockState(bx, by, bz).block in PadBlockTypes.all) found.add(BlockPos.asLong((x shl 4) + bx, (y shl 4) + by, (z shl 4) + bz))
			}
			return found.toLongArray()
		}
	}
}

/** Apart from [PadBlocks], which the unit tests use without the game's blocks. */
private object PadBlockTypes {
	val all = setOf(Blocks.SLIME_BLOCK, Blocks.END_PORTAL, Blocks.NETHER_PORTAL, Blocks.END_GATEWAY)
}

/**
 * Keeps a trip off the pads and portals of one level (pure apart from [blocks], one thread each): the [listed] ones and
 * every slime or portal block besides, which is all there is on an island nobody mapped. [closed] cells are the pad's own
 * columns and [MARGIN] cells around: a body at Speed 500 glides 1.7 blocks once the keys are up, and a warp may land a
 * little beside its cell. Without a list ([listed] null: it did not load) every cell is closed and no trip begins.
 *
 * - [plan] shows closed cells as walls to a search and the smoothing of what it found, [along] to feet on such a way;
 * - [past] lets a search onto the outermost of them, at a price that keeps it off where any other way will do;
 * - [keys] has the last word on the keys of every tick: no slide ends on a pad ([PadKeys]).
 */
internal class PadGuard(listed: List<TravelPad>?, private val blocks: PadBlocks = PadBlocks.NONE) {
	/** The blocks of one listed pad, or unlisted ones that touch each other; boxes of the list that overlap are one pad. */
	class Patch(private val pad: TravelPad?) {
		private var into: Patch? = null
		val listed: Boolean get() = pad != null

		/** It leaves the island, or nobody knows where it leads. */
		var leaves = pad == null || pad.kind == PadKind.EXIT
			private set

		fun root(): Patch = into?.root() ?: this

		fun join(other: Patch) {
			val mine = root()
			val its = other.root()
			if (mine === its) return
			its.into = mine
			mine.leaves = mine.leaves || its.leaves
		}
	}

	private val blind = listed == null

	/** The pad of every pad block, the cells it closes, and the height of the lowest pad block in a column ([column]). */
	private val pads = Long2ObjectOpenHashMap<Patch>()
	/** And how far they are from the nearest pad, squared. */
	private val margin = Long2IntOpenHashMap().apply { defaultReturnValue(FAR) }
	/** The chunks with cells of [margin]. */
	private val nearChunks = LongOpenHashSet()
	private val lowest = Long2IntOpenHashMap().apply { defaultReturnValue(FAR) }

	/** Sections read from [blocks], and for every section asked about those around it that were not loaded so far. */
	private val read = LongOpenHashSet()
	private val missing = Long2ObjectOpenHashMap<LongArrayList>()

	/** Sections asked about in this tick ([refresh]), and the last one of them. */
	private val asked = LongOpenHashSet()
	private var last = NO_SECTION
	private val slides = PadKeys(this)

	init {
		for (pad in listed.orEmpty()) {
			val patch = Patch(pad)
			for (x in pad.minX..pad.maxX) for (y in pad.minY..pad.maxY) for (z in pad.minZ..pad.maxZ) add(x, y, z, patch)
		}
	}

	private fun add(x: Int, y: Int, z: Int, patch: Patch) {
		val there = pads.putIfAbsent(BlockPos.asLong(x, y, z), patch)
		if (there != null) {
			// Two boxes of the list over each other are one pad; slime the live level shows inside a box is that box's.
			if (patch.listed) there.join(patch)
			return
		}
		if (!patch.listed) for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) {
			pads.get(BlockPos.asLong(x + dx, y + dy, z + dz))?.takeUnless { it.listed }?.join(patch)
		}
		lowest.mergeInt(column(x, z), y, ::minOf)
		for (cy in y - BELOW..y + ABOVE) for (dx in -MARGIN..MARGIN) for (dz in -MARGIN..MARGIN) {
			val gap = dx * dx + dz * dz
			if (gap <= MARGIN * MARGIN) margin.mergeInt(BlockPos.asLong(x + dx, cy, z + dz), gap, ::minOf)
		}
		for (cx in (x - MARGIN shr 4)..(x + MARGIN shr 4)) for (cz in (z - MARGIN shr 4)..(z + MARGIN shr 4)) nearChunks.add(ChunkPos.pack(cx, cz))
	}

	/** Once per tick on a live level: sections that were not loaded so far may be there now. */
	fun refresh() {
		asked.clear()
		last = NO_SECTION
	}

	/** Reads the section of a cell and its neighbours, whose pads may reach into it: once per [refresh] while one is not loaded. */
	private fun look(x: Int, y: Int, z: Int) {
		val section = SectionPos.asLong(x shr 4, y shr 4, z shr 4)
		if (section == last) return
		last = section
		if (asked.add(section)) missing.computeIfAbsent(section) { around(x shr 4, y shr 4, z shr 4) }.removeIf { read(it) }
	}

	private fun around(x: Int, y: Int, z: Int): LongArrayList {
		val sections = LongArrayList(27)
		for (sx in x - 1..x + 1) for (sy in y - 1..y + 1) for (sz in z - 1..z + 1) sections.add(SectionPos.asLong(sx, sy, sz))
		return sections
	}

	/** False while the section is not loaded. */
	private fun read(section: Long): Boolean {
		if (read.contains(section)) return true
		val found = blocks.inSection(SectionPos.x(section), SectionPos.y(section), SectionPos.z(section)) ?: return false
		read.add(section)
		for (block in found) add(BlockPos.getX(block), BlockPos.getY(block), BlockPos.getZ(block), Patch(null))
		return true
	}

	/** No body and no warp's landing in this cell: on a pad, in a portal, or within [MARGIN] of one. */
	fun closed(x: Int, y: Int, z: Int): Boolean {
		if (blind) return true
		look(x, y, z)
		return margin.containsKey(BlockPos.asLong(x, y, z))
	}

	/** A [closed] cell with a whole block between it and every pad. */
	private fun isRim(x: Int, y: Int, z: Int): Boolean = closed(x, y, z) && margin.get(BlockPos.asLong(x, y, z)) == MARGIN * MARGIN

	fun closed(cell: Long): Boolean = closed(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	/**
	 * [cells] with every closed cell as a wall. A trip may begin inside the margin (`/warp wizard` lands 1.5 blocks beside the
	 * portal) or end there: around [start], the cell the feet are in now, and the [goals] (a goal beside a pad, the landings of
	 * the rides a search may take, [PadLink.to]) the nearest pad gives way as far as the feet or the goal are from it, never
	 * more ([Stand]).
	 */
	fun plan(cells: WarpCells, start: Long? = null, vararg goals: Long): WarpCells =
		over(cells, stands(start, goals))

	/** The same for a search that may also lead past a pad along its rim, where nothing else leads on: out of a ladder two blocks beside a portal. */
	fun past(cells: WarpCells, start: Long, vararg goals: Long): Past = Past(cells, stands(start, goals))

	private fun stands(start: Long?, goals: LongArray): List<Stand> = listOfNotNull(start?.let { Stand(it, feet = true) }) + goals.map { Stand(it, feet = false) }

	/** [cells] for feet on one of [ways], each planned through [plan] or [past]: around their cells inside the margin what those open stays open. */
	fun along(cells: WarpCells, vararg ways: LongArray): WarpCells = over(cells, ways.flatMap { way -> way.map { Stand(it, feet = true) } }, rimBeside(*ways))

	/** A pad's margin reaches into the chunk of [cell], or one that the block beside it is in. */
	private fun isNear(cell: Long): Boolean {
		val x = BlockPos.getX(cell)
		val z = BlockPos.getZ(cell)
		return ((x - 1 shr 4)..(x + 1 shr 4)).any { cx -> ((z - 1 shr 4)..(z + 1 shr 4)).any { cz -> nearChunks.contains(ChunkPos.pack(cx, cz)) } }
	}

	/** Where a pad's rim is open beside its [Stand]s. */
	private fun interface Rim {
		fun opens(x: Int, y: Int, z: Int): Boolean
	}

	/** Where one of [ways] goes up or down beside a rim: it may stand outside of it before and after. A leap or warp, which goes further across, stays out of it. */
	private fun rimBeside(vararg ways: LongArray): Rim {
		val drops = ArrayList<BoundingBox>()
		for (way in ways) for (at in 1 until way.size) {
			val from = way[at - 1]
			val to = way[at]
			for (y in minOf(BlockPos.getY(from), BlockPos.getY(to))..maxOf(BlockPos.getY(from), BlockPos.getY(to)) step 16) look(BlockPos.getX(to), y, BlockPos.getZ(to))
			// Most of a way is far from every pad.
			if (!isNear(from) && !isNear(to)) continue
			if (BlockPos.getY(from) == BlockPos.getY(to) || abs(BlockPos.getX(from) - BlockPos.getX(to)) + abs(BlockPos.getZ(from) - BlockPos.getZ(to)) > MOST_ACROSS) continue
			// The head, also as it steps up, and the ladder's column between the two.
			val box = BoundingBox.fromCorners(BlockPos.of(from), BlockPos.of(to)).let { BoundingBox(it.minX() - 1, it.minY(), it.minZ() - 1, it.maxX() + 1, it.maxY() + 2, it.maxZ() + 1) }
			if ((box.minX()..box.maxX()).any { x -> (box.minZ()..box.maxZ()).any { z -> (box.minY()..box.maxY()).any { y -> isRim(x, y, z) } } }) drops += box
		}
		return Rim { x, y, z -> drops.any { x in it.minX()..it.maxX() && y in it.minY()..it.maxY() && z in it.minZ()..it.maxZ() } && isRim(x, y, z) }
	}

	/** What [past] shows a search: [plan]'s world with the rim of every pad open as well, for its [price]. */
	inner class Past(private val world: WarpCells, private val stands: List<Stand>) : WarpCells by over(world, stands, ::isRim) {
		private val inside = stands.filter { it.inside }

		/** What standing in feet cell ([x], [y], [z]) costs because it is a wall to [plan], in blocks of way. */
		fun price(x: Int, y: Int, z: Int): Double = if (isRimOnly(x, y, z) || isRimOnly(x, y + 1, z)) RIM_COST else 0.0

		/** The same for a climb or fall through the column ([x], [z]) between the heights [low] and [high]. */
		fun passing(x: Int, z: Int, low: Int, high: Int): Double = if ((low..high + 1).any { isRimOnly(x, it, z) }) RIM_COST else 0.0

		private fun isRimOnly(x: Int, y: Int, z: Int): Boolean = isRim(x, y, z) && inside.none { it.opens(x, y, z) }

		/** The world for pulling a [way] of that search taut: the rim is open only where the way leads along it anyway. */
		fun along(way: LongArray): WarpCells =
			over(world, stands + way.filter { price(BlockPos.getX(it), BlockPos.getY(it), BlockPos.getZ(it)) > 0.0 }.map { Stand(it, feet = true) }, rimBeside(way))
	}

	private fun over(cells: WarpCells, stands: List<Stand>, rim: Rim = Rim { _, _, _ -> false }): WarpCells {
		val inside = stands.filter { it.inside }
		return object : WarpCells {
			override fun info(x: Int, y: Int, z: Int): WarpBlockInfo {
				val info = cells.info(x, y, z)
				// Floors and walls near a pad stay what they are: only a body must not go there.
				return if (info.flags and WarpBlocks.PASSABLE == 0 || !closed(x, y, z) || rim.opens(x, y, z) || inside.any { it.opens(x, y, z) }) info else WarpBlocks.UNKNOWN_INFO
			}

			override fun flagsBeside(x: Int, y: Int, z: Int): Int = if (closed(x, y, z) && on(x, y, z)) WarpBlocks.UNKNOWN else cells.flagsBeside(x, y, z)

			override fun mayHaveLava(chunkX: Int, chunkZ: Int): Boolean = cells.mayHaveLava(chunkX, chunkZ)
		}
	}

	/** The keys that go down instead of the [wanted] ones so that [body] does not slide onto a pad; null when those may ([PadKeys]). */
	fun keys(cells: WarpCells, body: WalkSteering.Body, wanted: PadKeys.Keys): PadKeys.Keys? = slides.keys(cells, body, wanted)

	/** A pad was that close to the body at the last [keys]. */
	val isNear: Boolean get() = slides.isNear

	/** The columns with a pad within [reach] blocks of a body at ([x], [y], [z]), at its height or below it, into [found] ([column]). */
	fun columns(x: Int, y: Int, z: Int, reach: Int, found: LongArrayList) {
		found.clear()
		for (depth in 0..PadKeys.LOOK_DOWN step 16) look(x, y - depth, z)
		for (px in x - reach..x + reach) for (pz in z - reach..z + reach) {
			val column = column(px, pz)
			// A body steps up a block at most.
			if (lowest.get(column) <= y + BELOW + 1) found.add(column)
		}
	}

	/** The pad a body with its feet in cell ([x], [y], [z]) touches, null when a floor of [cells] lies between them. */
	fun touched(cells: WarpCells, x: Int, y: Int, z: Int): Patch? {
		for (at in y + BELOW downTo y - ABOVE) {
			pads.get(BlockPos.asLong(x, at, z))?.let { return it.root() }
			if (at < y && cells.info(x, at, z).top > 0.0) return null
		}
		return null
	}

	/** A body in cell ([x], [y], [z]) is on a pad or in a portal, a floor between them or not. */
	private fun on(x: Int, y: Int, z: Int): Boolean = (y - ABOVE..y + BELOW).any { pads.get(BlockPos.asLong(x, it, z)) != null }

	/** Every pad block a body in cell ([x], [y], [z]) would touch from at most [MARGIN] columns away: that distance squared, and its pad. */
	private inline fun near(x: Int, y: Int, z: Int, each: (Int, Patch) -> Unit) {
		for (dx in -MARGIN..MARGIN) for (dz in -MARGIN..MARGIN) {
			val gap = dx * dx + dz * dz
			if (gap > MARGIN * MARGIN) continue
			for (at in y - ABOVE..y + BELOW) pads.get(BlockPos.asLong(x + dx, at, z + dz))?.let { each(gap, it.root()) }
		}
	}

	/**
	 * A cell inside the margin where a way begins ([feet]: they are there now) or ends, and what it opens around itself:
	 * - only its own pad gives way, the one nearest to it; to every other pad the full [MARGIN] stays;
	 * - of that pad the cells at least as far away as the stand, so the way leads along it or off it, never closer;
	 * - the pad's own columns only when the stand is on it already, no lower than the stand, and never an exit's. Slime in no
	 *   list counts as an exit, unless feet are on it now, or on a floor over it, and nothing happened;
	 * - the cell the feet are in, whatever is under it.
	 */
	inner class Stand(cell: Long, private val feet: Boolean) {
		private val x = BlockPos.getX(cell)
		private val y = BlockPos.getY(cell)
		private val z = BlockPos.getZ(cell)
		private var own: Patch? = null
		private var gap = FAR
		private val onto: Boolean

		init {
			for (height in y..y + 1) if (closed(x, height, z)) near(x, height, z) { distance, pad ->
				if (distance < gap) {
					gap = distance
					own = pad
				}
			}
			val pad = own
			onto = gap == 0 && pad != null && if (pad.listed) !pad.leaves else feet && on(x, y, z)
		}

		val inside: Boolean get() = own != null

		fun opens(cx: Int, cy: Int, cz: Int): Boolean {
			if (feet && cx == x && cz == z && cy in y..y + 1) return true
			if (abs(cx - x) > STAND_REACH || abs(cz - z) > STAND_REACH || abs(cy - y) > STAND_REACH) return false
			val mine = own?.root()
			var distance = FAR
			near(cx, cy, cz) { to, pad ->
				if (pad !== mine) return false
				distance = minOf(distance, to)
			}
			return distance >= gap && (distance > 0 || (onto && cy >= y))
		}
	}

	companion object {
		/** Cells around a pad that stay closed (measured on the island maps: 4 of 23,000 places are lost by it; docs/travel-pads.md). */
		const val MARGIN = 2

		/** A cell of a pad's rim costs a search as much as so many blocks of way ([Past]): a slide from there is caught by the [keys] alone. */
		const val RIM_COST = 50.0

		/** Blocks from the foot of a climb to its end, or from an edge to where it is fallen down. */
		private const val MOST_ACROSS = 2

		/** Heights of body cells that count as on a pad: from one below its block (the head in a portal) to a jump above. */
		const val BELOW = 1
		const val ABOVE = 3
		private const val STAND_REACH = 6
		private const val FAR = Int.MAX_VALUE
		private const val NO_SECTION = Long.MIN_VALUE

		/** Key of the column ([x], [z]). */
		private fun column(x: Int, z: Int): Long = BlockPos.asLong(x, 0, z)
	}
}
