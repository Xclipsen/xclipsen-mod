package de.xclipsen.ircbridge.automation.travel

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.core.BlockPos
import org.slf4j.LoggerFactory
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** What a [TravelPad] does with a body that touches it. */
internal enum class PadKind {
	/** Another island: never touched by a bot. */
	EXIT,

	/** Portal blocks to another part of the same island. */
	PORTAL,

	/** Slime that throws, or a teleport pad that takes, to another part of the same island. */
	PAD_INSIDE,

	/** Slime that throws straight up past the floor above; the body has to steer onto it. */
	LIFT,
}

/** Blocks of an island (inclusive box) that move a body which touches them. */
internal class TravelPad(
	val island: IslandType, val kind: PadKind,
	val minX: Int, val minY: Int, val minZ: Int, val maxX: Int, val maxY: Int, val maxZ: Int,
	/** The island behind an [PadKind.EXIT]. */
	val to: IslandType?,
	/** The standing cell a ride ends on ([BlockPos.asLong]); null for an exit and where nobody knows it. */
	val lands: Long?,
	/** Where the entry comes from: `terrain` (the blocks on the map), `graph` (SkyHanni's island graphs) or both. */
	val sure: String,
) {
	/** A slime patch that throws; a pad without any on the map teleports. */
	val slime: Boolean get() = "terrain" in sure && kind != PadKind.PORTAL

	/** Cells between column ([x], [z]) and the box, squared; 0 above and below it. */
	fun gap(x: Int, z: Int): Int {
		val dx = maxOf(minX - x, 0, x - maxX)
		val dz = maxOf(minZ - z, 0, z - maxZ)
		return dx * dx + dz * dz
	}

	/** Blocks from ([x], [z]) to its edge, 0 above it. */
	fun distance(x: Double, z: Double): Double = hypot(maxOf(minX - x, 0.0, x - (maxX + 1)), maxOf(minZ - z, 0.0, z - (maxZ + 1)))

	override fun toString(): String = "$island $kind $minX $minY $minZ..$maxX $maxY $maxZ"
}

/**
 * A ride for the planner: from a cell just outside the pad's closed margin straight onto it, and out at [to]. Nobody has
 * ridden one in the game with the bot yet, so [ticks] is an estimate.
 */
internal class PadLink(val pad: TravelPad, val to: Long) {
	/** From the first touch until the feet stand at [to]. */
	val ticks: Int = run {
		val dx = BlockPos.getX(to) - (pad.minX + pad.maxX) / 2.0
		val dy = (BlockPos.getY(to) - pad.maxY).toDouble()
		val dz = BlockPos.getZ(to) - (pad.minZ + pad.maxZ) / 2.0
		when {
			// Up to the top of a throw under vanilla gravity (√(2h / 0.08)), then sideways onto the floor.
			pad.kind == PadKind.LIFT -> 5.0 * sqrt(dy.coerceAtLeast(0.0)) + SETTLE_TICKS
			pad.kind == PadKind.PAD_INSIDE && pad.slime -> SETTLE_TICKS + FLIGHT_TICKS_PER_BLOCK * sqrt(dx * dx + dy * dy + dz * dz)
			else -> TELEPORT_TICKS
		}.toInt()
	}

	/**
	 * Where on the pad the feet arrive on a straight walk from standing cell ([x], [y], [z]), or null when no such walk
	 * leads there. [cells]: the world without closed pads.
	 */
	fun board(cells: WarpCells, x: Int, y: Int, z: Int): Long? {
		if (pad.gap(x, z) !in BOARD_GAP) return null
		val px = x.coerceIn(pad.minX, pad.maxX)
		val pz = z.coerceIn(pad.minZ, pad.maxZ)
		val feet = WalkCells.feetY(cells, x, y, z)
		for (py in pad.minY..pad.maxY + 1) {
			if (WalkCells.standable(cells, px, py, pz) && WalkCells.lineWalkable(cells, x + 0.5, z + 0.5, px + 0.5, pz + 0.5, y, feet, py)) {
				return BlockPos.asLong(px, py, pz)
			}
		}
		return null
	}

	/** Its price for [WalkSearch] in blocks at [ticksPerBlock], from [from]: never below the search's estimate of the way there. */
	fun cost(from: Long, ticksPerBlock: Double): Double {
		val dx = abs(BlockPos.getX(to) - BlockPos.getX(from)).toDouble()
		val dz = abs(BlockPos.getZ(to) - BlockPos.getZ(from)).toDouble()
		return max(max(dx, dz) + (sqrt(2.0) - 1.0) * min(dx, dz), BOARD_BLOCKS + ticks / ticksPerBlock)
	}

	companion object {
		/** [TravelPad.gap] of the cells a ride starts from: the first ones outside [PadGuard.MARGIN]. */
		val BOARD_GAP = PadGuard.MARGIN * PadGuard.MARGIN + 1..10
		private const val BOARD_BLOCKS = 3.5
		private const val SETTLE_TICKS = 10.0
		private const val TELEPORT_TICKS = 20.0
		private const val FLIGHT_TICKS_PER_BLOCK = 1.0
	}
}

/** The rides of [links] by the cell they start from, for one search on [cells] (the world without closed pads). */
internal class PadRides(private val cells: WarpCells, links: List<PadLink>) {
	private val near = Long2ObjectOpenHashMap<MutableList<PadLink>>()

	init {
		for (link in links) {
			val pad = link.pad
			for (x in pad.minX - REACH..pad.maxX + REACH) for (z in pad.minZ - REACH..pad.maxZ + REACH) {
				if (pad.gap(x, z) !in PadLink.BOARD_GAP) continue
				for (y in pad.minY - PadGuard.BELOW..pad.maxY + PadGuard.ABOVE) near.computeIfAbsent(BlockPos.asLong(x, y, z)) { ArrayList(1) }.add(link)
			}
		}
	}

	/** The rides a body standing in [cell] can walk onto. */
	fun from(cell: Long): List<PadLink> {
		val links = near.get(cell) ?: return emptyList()
		return links.filter { it.board(cells, BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell)) != null }
	}

	private companion object {
		const val REACH = PadGuard.MARGIN + 1
	}
}

/**
 * The launch pads, portals and lifts of the islands and the places without abilities (`assets/xclipsen/data/pads.json`,
 * checked against the island maps by `scripts/travel-pads-check.py`). The same for every player and every lobby.
 * [PadGuard] keeps the walk and the warps off them; docs/travel-pads.md.
 */
internal object TravelPads {
	/** A place where Hypixel takes no AOTV and no Etherwarp: the whole island, a sidebar [place] of it, or while [menuItem] lies in the menu's slot. */
	internal class NoAbilities(val island: IslandType, val place: String?, val menuItem: String?, val why: String)

	internal class Data(val pads: List<TravelPad>, val noAbilities: List<NoAbilities>)

	private val data: Data? by lazy { load(::resource) }
	private val byIsland: Map<IslandType, List<TravelPad>> by lazy { data?.pads.orEmpty().groupBy { it.island } }
	private val guards = HashMap<IslandType, PadGuard>()

	/** The list from [text], or null when it does not load: then nobody knows where the exits are, and nothing travels. */
	internal fun load(text: () -> String): Data? = try {
		parse(text())
	} catch (exception: Exception) {
		LOGGER.error("Failed to load the pad list: no trip and no warp until the mod is whole again", exception)
		null
	}

	/** The pads of [island], none on most; null when the list did not load. */
	fun on(island: IslandType): List<TravelPad>? = if (data == null) null else byIsland[island].orEmpty()

	/**
	 * The listed pads of [island] as closed cells, with every slime and portal block [blocks] finds beside them. Without the
	 * list it closes every cell.
	 */
	fun guard(island: IslandType, blocks: PadBlocks = PadBlocks.NONE): PadGuard = PadGuard(on(island), blocks)

	/** A body or a warp's landing must stay out of cell ([x], [y], [z]) for a listed pad of [island]. Client thread only. */
	fun closed(island: IslandType, x: Int, y: Int, z: Int): Boolean = guards.getOrPut(island) { guard(island) }.closed(x, y, z)

	/** The rides inside [island] with a known end. [lifts]: the player has seen one work, so lifts count too. */
	fun links(island: IslandType, lifts: Boolean = false): List<PadLink> = on(island).orEmpty().mapNotNull { pad ->
		pad.lands?.takeIf { lifts || pad.kind != PadKind.LIFT }?.let { PadLink(pad, it) }
	}

	/**
	 * Why AOTV and Etherwarp do not work where the player is, or null: on [island], with [place] the sidebar's place line
	 * ("⏣ Dojo") and [menuItem] the SkyBlock id of the item in the ninth hotbar slot.
	 */
	fun noAbilities(island: IslandType, place: String?, menuItem: String?): String? {
		val rules = data?.noAbilities ?: return "the pad list did not load"
		return rules.firstOrNull { rule ->
			rule.island == island && (rule.place == null || place?.contains(rule.place, ignoreCase = true) == true) &&
				(rule.menuItem == null || rule.menuItem == menuItem)
		}?.why
	}

	internal fun resource(): String =
		requireNotNull(TravelPads::class.java.getResourceAsStream(RESOURCE)) { "bundled $RESOURCE is missing" }.bufferedReader().use { it.readText() }

	/** Every line checked; throws on the first bad one. */
	internal fun parse(json: String): Data {
		val root = JsonParser.parseString(json).asJsonObject
		require(root["format"].asInt == FORMAT) { "unknown format" }
		val boxes = HashSet<Pair<IslandType, List<Int>>>()
		val pads = root.getAsJsonArray("pads").map { element ->
			val line = element.asJsonObject
			require(boxes.add(IslandType.valueOf(line["island"].asString) to ints(line.getAsJsonArray("box")))) { "a box is there twice: $line" }
			pad(line)
		}
		return Data(pads, root.getAsJsonArray("noAbilities").map { rule(it.asJsonObject) })
	}

	private fun pad(line: JsonObject): TravelPad {
		val kind = PadKind.valueOf(line["kind"].asString.uppercase())
		val box = ints(line.getAsJsonArray("box"))
		require(box.size == 6 && (0..2).all { box[it + 3] - box[it] in 0..MAX_SIZE }) { "bad box: $line" }
		// How many of them are slime or portal, for scripts/travel-pads-check.py; without it all are.
		val blocks = line["blocks"]?.asInt
		require(blocks == null || blocks in 1 until (0..2).fold(1) { size, it -> size * (box[it + 3] - box[it] + 1) }) { "bad number of blocks: $line" }
		val to = line["to"]?.asString?.let(IslandType::valueOf)
		require((kind == PadKind.EXIT) == (to != null)) { "an exit, and only an exit, leads to an island: $line" }
		val lands = line.getAsJsonArray("lands")?.let(::ints)
		require(lands == null || (lands.size == 3 && kind != PadKind.EXIT)) { "bad landing: $line" }
		val sure = line["sure"].asString
		require(sure in SOURCES) { "unknown source: $line" }
		return TravelPad(
			IslandType.valueOf(line["island"].asString), kind, box[0], box[1], box[2], box[3], box[4], box[5],
			to, lands?.let { BlockPos.asLong(it[0], it[1], it[2]) }, sure,
		)
	}

	private fun rule(line: JsonObject) =
		NoAbilities(IslandType.valueOf(line["island"].asString), line["place"]?.asString, line["menuItem"]?.asString, line["why"].asString)

	private fun ints(array: JsonArray): List<Int> = array.map { it.asInt }

	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/pads")
	private const val RESOURCE = "/assets/xclipsen/data/pads.json"
	private const val FORMAT = 1
	private const val MAX_SIZE = 32
	private val SOURCES = setOf("terrain", "graph", "terrain+graph")
}
